package cn.zhupi.android.app.ui
import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn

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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import cn.zhupi.android.app.ui.screen.friendlyLineRes
import cn.zhupi.android.app.ui.screen.displayTitle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import cn.zhupi.android.app.R
import cn.zhupi.android.app.notifications.ConversationNotificationTracker
import cn.zhupi.android.app.notifications.LocalNotificationNotifier
import cn.zhupi.android.app.settings.AppSettingsStore
import cn.zhupi.android.app.ui.chat.ChatMentionHandoffBox
import cn.zhupi.android.app.ui.screen.AboutScreen
import cn.zhupi.android.app.ui.screen.ArchivesScreen
import cn.zhupi.android.app.ui.screen.AutomationsScreen
import cn.zhupi.android.app.ui.screen.AppearanceScreen
import cn.zhupi.android.app.ui.screen.CapabilityListScreen
import cn.zhupi.android.app.ui.screen.ChatScreen
import cn.zhupi.android.app.ui.screen.ConnectScreen
import cn.zhupi.android.app.ui.screen.DevicesScreen
import cn.zhupi.android.app.ui.screen.DesktopSettingsScreen
import cn.zhupi.android.app.ui.screen.HooksScreen
import cn.zhupi.android.app.ui.screen.ProjectsScreen
import cn.zhupi.android.app.ui.screen.SubagentsScreen
import cn.zhupi.android.app.ui.screen.SharePreviewScreen
import cn.zhupi.android.app.ui.screen.FilePreviewScreen
import cn.zhupi.android.app.ui.screen.FileTreeScreen
import cn.zhupi.android.app.ui.screen.FilesScreen
import cn.zhupi.android.app.ui.screen.LanguageSettingsScreen
import cn.zhupi.android.app.ui.screen.LoginScreen
import cn.zhupi.android.app.ui.screen.ScanScreen
import cn.zhupi.android.app.ui.screen.SessionsScreen
import cn.zhupi.android.app.ui.screen.TaskOutputScreen
import cn.zhupi.android.app.ui.screen.SettingsScreen
import cn.zhupi.android.app.ui.screen.UsageStatsScreen
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.store.ConversationEvent
import kotlinx.coroutines.launch

/** AppSession 装配面（深层占位屏后续经此取 Store 面而不必逐层传参）。 */
val LocalAppSession = staticCompositionLocalOf<AppSession> {
    error("AppSession 未装配（ZhupiApplication/MainActivity 接线缺失）")
}

/** 应用设置装配面（开发者模式/语言偏好；ZhupiApplication 构造，全导航树可达）。 */
val LocalAppSettings = staticCompositionLocalOf<AppSettingsStore> {
    error("AppSettingsStore 未装配（ZhupiApplication/MainActivity 接线缺失）")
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
fun ZhupiApp(
    session: AppSession,
    settings: AppSettingsStore,
    /** 009：冷启/热链带进来的分享 code（null = 非分享进入）。 */
    initialShareCode: String? = null,
    /** P-01：点击本地通知带入的目标会话 id（null = 非通知进入）。 */
    openSessionId: String? = null,
    onConsumeOpenSessionId: () -> Unit = {},
) {
    val navController = rememberNavController()
    val uiScope = androidx.compose.runtime.rememberCoroutineScope()
    val context = LocalContext.current
    val developerModePersisted by settings.developerMode.collectAsStateWithLifecycle()
    val effectiveDeveloperMode = developerModePersisted || settings.developerModeStartupArgument
    val notificationsEnabled by settings.notificationsEnabled.collectAsStateWithLifecycle()
    var openManualConnectRequested by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(false)
    }
    val autoNotifPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        settings.markNotificationPermissionPrompted()
    }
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
        val tabRoutes = setOf(Routes.SESSIONS, Routes.PENDING_APPROVALS, Routes.SETTINGS)
        val currentRoute by navController.currentBackStackEntryAsState()
        val currentRouteName = currentRoute?.destination?.route
        val activeChatSessionId = if (currentRouteName == Routes.CHAT) {
            currentRoute?.arguments?.getString("sessionId")
        } else {
            null
        }
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        var wakeBannerCount by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf<Int?>(null)
        }
        var lastObservedPendingCount by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf<Int?>(null)
        }
        var pendingSessionIds by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf<Set<String>>(emptySet())
        }
        var wasInBackground by androidx.compose.runtime.remember {
            androidx.compose.runtime.mutableStateOf(false)
        }
        androidx.compose.runtime.DisposableEffect(lifecycleOwner, currentRouteName, activeChatSessionId) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                when (event) {
                    androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                        wasInBackground = true
                    }
                    androidx.lifecycle.Lifecycle.Event.ON_START -> {
                        // 探测只在**真实的前台恢复**时做。本观察者以路由为 key，每次切页
                        // 都会销毁重建；而新观察者注册到 RESUMED 生命周期时，框架会把
                        // ON_CREATE/ON_START/ON_RESUME 补发给它——此前无条件探测 = 每次
                        // 切页一次 listSessions 探活，桌面一慢（5s）或方法被拒就重连
                        // （2026-12-20 模拟器走查实证：连续切页两次重连互相 teardown，
                        // 健康连接被掐断落「连不上电脑」门页）。wasInBackground 只在
                        // ON_STOP 置位，是「真从后台回来」的可靠判据。
                        if (wasInBackground) {
                            uiScope.launch { session.probeAndRecoverIfNeeded() }
                            wasInBackground = false
                            val latestCount = lastObservedPendingCount ?: 0
                            if (PendingApprovalWakePolicy.shouldPresentOnForegroundReturn(
                                    pendingCount = latestCount,
                                    currentRouteName = currentRouteName,
                                    activeChatSessionId = activeChatSessionId,
                                    pendingSessionIds = pendingSessionIds,
                                )
                            ) {
                                wakeBannerCount = latestCount
                            }
                        }
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        androidx.compose.runtime.LaunchedEffect(wakeBannerCount) {
            if (wakeBannerCount != null) {
                kotlinx.coroutines.delay(5_000)
                wakeBannerCount = null
            }
        }
        androidx.compose.runtime.LaunchedEffect(currentRouteName) {
            if (currentRouteName == Routes.PENDING_APPROVALS) {
                wakeBannerCount = null
            }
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
        // F-1②：网络恢复触发掉线自动重连（iOS AppSession NWPathMonitor 同构）。默认网络
        // `onAvailable` → AppSession.onNetworkRestored() 自行判定（只在「曾连接后掉线、退避
        // 窗口已耗尽」触发，10s 节流；ConnectFailed / 连接流程中一律不动）。本 effect 只挂
        // session，**不挂路由 key**（§5-28(c)：带路由 key 的观察者每次切页被补发生命周期）。
        // 注册瞬间框架会补发一次当前网络的 onAvailable——那时 mode 不是 Disconnected，无副作用。
        val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
        androidx.compose.runtime.DisposableEffect(session, appContext) {
            val connectivity = appContext.getSystemService(android.net.ConnectivityManager::class.java)
            val callback = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    session.onNetworkRestored()
                }
            }
            connectivity?.registerDefaultNetworkCallback(callback)
            onDispose { runCatching { connectivity?.unregisterNetworkCallback(callback) } }
        }
        val bypassGateRoutes = setOf(Routes.CONNECT, Routes.LOGIN, Routes.SCAN, Routes.SHARE, Routes.DEVICES)
        val onConnectRoute = currentRouteName in bypassGateRoutes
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
        val versionMismatch by session.versionMismatch.collectAsStateWithLifecycle()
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
        // P-01 本地通知点击跳转：连接就绪即直达目标会话并核销 intent 状态
        androidx.compose.runtime.LaunchedEffect(openSessionId, mode) {
            val targetId = openSessionId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
            if (mode is AppSession.Mode.Connected) {
                onConsumeOpenSessionId()
                navController.navigate(Routes.chat(targetId)) {
                    launchSingleTop = true
                }
            }
        }
        // D18 显示思考过程（iOS ChatView.swift:141 随装配写入 remote.showThinkingProcess
        // 同口径）：装配面（epoch 换源）落持久化偏好初值——新 Store 默认 true，不回写
        // 会让「关闭思考过程」在重连后失守；开关变更即时写入由设置页 toggle 承担
        val surfaceForThinking by session.storeSurface.collectAsStateWithLifecycle()
        androidx.compose.runtime.LaunchedEffect(surfaceForThinking.epoch) {
            (surfaceForThinking.conversation as? cn.zhupi.android.store.RemoteConversationStore)
                ?.setShowThinkingProcessInPlace(settings.showThinkingProcess.value)
        }
        // P-01 / P-09 本地通知：连接态首次按需申请 POST_NOTIFICATIONS + 监听常驻 sessions-index
        // 待批 0→N 与运行态完成/失败（首帧快照仅建基线不炸历史通知）
        androidx.compose.runtime.LaunchedEffect(mode, notificationsEnabled) {
            if (mode is AppSession.Mode.Connected && notificationsEnabled) {
                LocalNotificationNotifier.ensureChannels(context)
                if (Build.VERSION.SDK_INT >= 33 &&
                    !settings.notificationPermissionPrompted &&
                    !LocalNotificationNotifier.hasRuntimePostPermission(context)
                ) {
                    settings.markNotificationPermissionPrompted()
                    autoNotifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        }
        androidx.compose.runtime.LaunchedEffect(surfaceForThinking.epoch, mode, notificationsEnabled) {
            if (mode !is AppSession.Mode.Connected) {
                LocalNotificationNotifier.syncOngoingRunningNotification(context, emptyList(), false)
                return@LaunchedEffect
            }
            val indexStore = surfaceForThinking.sessionsIndex ?: return@LaunchedEffect
            val tracker = ConversationNotificationTracker()
            runCatching { indexStore.ensureSubscribed() }
            indexStore.observeConversations().collect { event ->
                if (event is ConversationEvent.ConversationsReplaced) {
                    val activeConvs = event.conversations.filter { !it.isArchived }
                    val newPendingIds = activeConvs
                        .filter { it.pendingApprovalCount > 0 }
                        .map { it.id }
                        .toSet()
                    val newPendingTotal = activeConvs.sumOf { it.pendingApprovalCount }
                    pendingSessionIds = newPendingIds
                    unreadBadge = activeConvs.sumOf { it.unreadCount }
                    pendingBadge = newPendingTotal
                    if (newPendingTotal == 0) {
                        wakeBannerCount = null
                    } else if (PendingApprovalWakePolicy.shouldPresentOnCountChange(
                            previousCount = lastObservedPendingCount,
                            newCount = newPendingTotal,
                            currentRouteName = currentRouteName,
                            activeChatSessionId = activeChatSessionId,
                            pendingSessionIds = newPendingIds,
                        )
                    ) {
                        wakeBannerCount = newPendingTotal
                    }
                    lastObservedPendingCount = newPendingTotal

                    LocalNotificationNotifier.syncOngoingRunningNotification(
                        context = context,
                        conversations = activeConvs,
                        enabled = settings.notificationsEnabled.value,
                    )
                    val items = tracker.onSnapshot(
                        event.conversations,
                        // 通知兜底标题在组合外解析（tracker 是纯状态机无 Android 依赖）
                        fallbackTaskTitle = context.getString(R.string.notif_fallback_task_title),
                    )
                    if (settings.notificationsEnabled.value) {
                        val isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(
                            androidx.lifecycle.Lifecycle.State.RESUMED,
                        )
                        for (item in items) {
                            if (isResumed && activeChatSessionId == item.taskID) continue
                            LocalNotificationNotifier.post(context, item)
                        }
                    }
                }
            }
        }
        // R1 底部导航壳（2026-11-25 与 iOS 三 tab 对位——会话/待批/设置）。
        // 保持 Scaffold / NavHost 常驻不因重连闸门销毁栈状态；闸门激活时以覆盖层承接，
        // 同时对扫码/登录/分享路由放行。
        androidx.compose.foundation.layout.Box(
            modifier = Modifier.fillMaxSize(),
        ) {
        val showBottomTabs = !gateActive &&
            currentRouteName in tabRoutes &&
            (mode is AppSession.Mode.Connected || allowOfflineBrowsing)
        androidx.compose.material3.Scaffold(
            bottomBar = {
                if (showBottomTabs) {
                    val tabColors = NavigationBarItemDefaults.colors(
                        indicatorColor = Color.Transparent,
                        selectedIconColor = cn.zhupi.android.app.ui.theme.ZhupiAccent,
                        selectedTextColor = cn.zhupi.android.app.ui.theme.ZhupiAccent,
                        unselectedIconColor = cn.zhupi.android.app.ui.theme.ZhupiText3,
                        unselectedTextColor = cn.zhupi.android.app.ui.theme.ZhupiText3,
                    )
                    Column {
                        if (allowOfflineBrowsing) {
                            ZhupiConnectionBanner(
                                session = session,
                                mode = mode,
                                onAction = {
                                    if (mode is AppSession.Mode.Connecting) {
                                        session.cancelConnecting()
                                    } else {
                                        uiScope.launch { session.reconnect() }
                                    }
                                },
                            )
                        }
                        HorizontalDivider(
                            thickness = 1.dp,
                            color = cn.zhupi.android.app.ui.theme.ZhupiBorder,
                        )
                        androidx.compose.material3.NavigationBar(
                            containerColor = cn.zhupi.android.app.ui.theme.ZhupiTabbarBg,
                            tonalElevation = 0.dp,
                        ) {
                            NavigationBarItem(
                                selected = currentRouteName == Routes.SESSIONS,
                                onClick = {
                                    navController.navigate(Routes.SESSIONS) {
                                        // A-D6：tab 切换的弹出锚点 = 会话列表（连接后的事实根页）。此前锚在图的
                                        // startDestination（CONNECT）——连接转场已把它 inclusive 弹掉，popUpTo 找不到
                                        // 锚点即空操作：切 tab 全是压栈，根页按返回键在历史 tab 间倒着循环
                                        // （LIST→…→返回→设置→返回→待批）。锚到 SESSIONS：非首页 tab 返回 = 回会话
                                        // 列表，会话列表再返回 = 退出应用（Material 底栏返回语义）。
                                        popUpTo(Routes.SESSIONS) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                colors = tabColors,
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (unreadBadge > 0) {
                                                Badge(
                                                    containerColor = cn.zhupi.android.app.ui.theme.ZhupiOrangeBright,
                                                    modifier = Modifier.border(
                                                        1.5.dp,
                                                        cn.zhupi.android.app.ui.theme.ZhupiTabbarBg,
                                                        androidx.compose.foundation.shape.CircleShape,
                                                    ),
                                                ) {
                                                    androidx.compose.material3.Text(
                                                        unreadBadge.toString(),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = cn.zhupi.android.app.ui.theme.ZhupiBadgeFg,
                                                    )
                                                }
                                            }
                                        },
                                    ) {
                                        androidx.compose.material3.Icon(
                                            imageVector = if (currentRouteName == Routes.SESSIONS) {
                                                Icons.Filled.ChatBubble
                                            } else {
                                                Icons.Outlined.ChatBubbleOutline
                                            },
                                            contentDescription = null,
                                            modifier = Modifier.size(22.dp),
                                        )
                                    }
                                },
                                label = {
                                    androidx.compose.material3.Text(
                                        // Tab 标签查表（裸字面量在英文 locale 直出中文——iOS
                                        // 2026-12-20 走查第 3 轮英文轮同缺陷，双端同修）
                                        stringResource(R.string.trigger_section_sessions),
                                        fontSize = 11.sp,
                                        fontWeight = if (currentRouteName == Routes.SESSIONS) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Medium
                                        },
                                    )
                                },
                                modifier = androidx.compose.ui.Modifier.testTag("14-tab-sessions"),
                            )
                            NavigationBarItem(
                                selected = currentRouteName == Routes.PENDING_APPROVALS,
                                onClick = {
                                    navController.navigate(Routes.PENDING_APPROVALS) {
                                        popUpTo(Routes.SESSIONS) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                colors = tabColors,
                                icon = {
                                    BadgedBox(
                                        badge = {
                                            if (pendingBadge > 0) {
                                                Badge(
                                                    containerColor = cn.zhupi.android.app.ui.theme.ZhupiSeal,
                                                    modifier = Modifier.border(
                                                        1.5.dp,
                                                        cn.zhupi.android.app.ui.theme.ZhupiTabbarBg,
                                                        androidx.compose.foundation.shape.CircleShape,
                                                    ),
                                                ) {
                                                    androidx.compose.material3.Text(
                                                        pendingBadge.toString(),
                                                        fontSize = 10.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = cn.zhupi.android.app.ui.theme.ZhupiBadgeFg,
                                                    )
                                                }
                                            }
                                        },
                                    ) {
                                        // V-08：选中或有待批时点亮朱磦实印；未选中且无待批时用单色 text3 墨灰线框「批」印（不再叠 0.5 alpha 褪成肉粉）
                                        if (currentRouteName == Routes.PENDING_APPROVALS || pendingBadge > 0) {
                                            androidx.compose.foundation.Image(
                                                painter = androidx.compose.ui.res.painterResource(
                                                    cn.zhupi.android.app.R.drawable.brand_seal,
                                                ),
                                                contentDescription = null,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        } else {
                                            Box(
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .border(
                                                        1.5.dp,
                                                        cn.zhupi.android.app.ui.theme.ZhupiText3,
                                                        androidx.compose.foundation.shape.RoundedCornerShape(4.dp),
                                                    ),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                androidx.compose.material3.Text(
                                                    text = "批",
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    fontFamily = androidx.compose.ui.text.font.FontFamily.Serif,
                                                    color = cn.zhupi.android.app.ui.theme.ZhupiText3,
                                                )
                                            }
                                        }
                                    }
                                },
                                label = {
                                    androidx.compose.material3.Text(
                                        stringResource(R.string.pending_tab_title),
                                        fontSize = 11.sp,
                                        fontWeight = if (currentRouteName == Routes.PENDING_APPROVALS) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Medium
                                        },
                                    )
                                },
                                modifier = androidx.compose.ui.Modifier.testTag("14-tab-pending"),
                            )
                            NavigationBarItem(
                                selected = currentRouteName == Routes.SETTINGS,
                                onClick = {
                                    navController.navigate(Routes.SETTINGS) {
                                        popUpTo(Routes.SESSIONS) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                colors = tabColors,
                                icon = {
                                    androidx.compose.material3.Icon(
                                        imageVector = if (currentRouteName == Routes.SETTINGS) {
                                            Icons.Filled.Settings
                                        } else {
                                            Icons.Outlined.Settings
                                        },
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                    )
                                },
                                label = {
                                    androidx.compose.material3.Text(
                                        stringResource(R.string.settings_title),
                                        fontSize = 11.sp,
                                        fontWeight = if (currentRouteName == Routes.SETTINGS) {
                                            FontWeight.SemiBold
                                        } else {
                                            FontWeight.Medium
                                        },
                                    )
                                },
                                modifier = androidx.compose.ui.Modifier.testTag("14-tab-settings"),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = Routes.CONNECT,
                modifier = if (showBottomTabs) {
                    Modifier.padding(bottom = innerPadding.calculateBottomPadding())
                } else {
                    Modifier
                },
            ) {
            composable(Routes.CONNECT) {
                ConnectScreen(
                    session = session,
                    settings = settings,
                    onOpenScan = { navController.navigate(Routes.SCAN) },
                    onOpenSessions = {
                        navController.navigate(Routes.SESSIONS) {
                            popUpTo(Routes.CONNECT) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onOpenLogin = { navController.navigate(Routes.LOGIN) },
                    onOpenDevices = { navController.navigate(Routes.DEVICES) },
                    onOpenSettings = { navController.navigate(Routes.SETTINGS) },
                    openManualOnLaunch = openManualConnectRequested,
                    onManualLaunchConsumed = { openManualConnectRequested = false },
                )
            }
            // 001-登录（Relay V2 账户层：拿 JWT → 设备目录自动落点）
            composable(Routes.LOGIN) {
                LoginScreen(
                    session = session,
                    onClose = { navController.popBackStack() },
                    onLoggedIn = {
                        // LoginScreen 已执行 autoConnectAfterLogin()；唯一在线设备自动连接
                        // 成功时 mode=Connected，直接进会话列表，不再多落一次设备选择页。
                        if (session.mode.value is AppSession.Mode.Connected) {
                            navController.navigate(Routes.SESSIONS) {
                                popUpTo(navController.graph.findStartDestination().id) {
                                    inclusive = true
                                }
                                launchSingleTop = true
                            }
                        } else {
                            navController.navigate(Routes.DEVICES) {
                                launchSingleTop = true
                            }
                        }
                    },
                    onScanPair = {
                        navController.navigate(Routes.SCAN) { launchSingleTop = true }
                    },
                    developerMode = effectiveDeveloperMode,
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
                    onManualInput = {
                        openManualConnectRequested = true
                        if (!navController.popBackStack(Routes.CONNECT, inclusive = false)) {
                            navController.navigate(Routes.CONNECT) { launchSingleTop = true }
                        }
                    },
                )
            }
            // 设置能力清单（记忆/技能/MCP/插件；iOS RemoteCapabilityListPage 对位，只读）
            composable(
                route = Routes.CAPABILITY,
                arguments = listOf(androidx.navigation.navArgument("kind") { type = androidx.navigation.NavType.StringType }),
            ) { entry ->
                val kind = when (entry.arguments?.getString("kind").orEmpty()) {
                    "skills" -> cn.zhupi.android.connection.CapabilityKind.skills
                    "mcp" -> cn.zhupi.android.connection.CapabilityKind.mcp
                    "plugins" -> cn.zhupi.android.connection.CapabilityKind.plugins
                    "offPeak" -> cn.zhupi.android.connection.CapabilityKind.offPeak
                    else -> cn.zhupi.android.connection.CapabilityKind.memory
                }
                CapabilityListScreen(
                    session = session,
                    kind = kind,
                    onBack = { navController.popBackStack() },
                    onOpenChat = { id ->
                        navController.navigate(Routes.chat(id)) {
                            launchSingleTop = true
                        }
                    },
                )
            }
            // 015 外观（跟随系统 / 浅色 / 深色；即时生效 + 持久化）
            composable(Routes.APPEARANCE) {
                AppearanceScreen(settings = settings, onBack = { navController.popBackStack() })
            }
            // D18 诊断与日志（connect.log 导出 + 系统分享；凭据防御脱敏同口径）
            composable(Routes.DIAGNOSTICS) {
                cn.zhupi.android.app.ui.screen.DiagnosticsScreen(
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
                    // P-06：首页直通全局搜索（会话 + 文件）以及轻量「文件」「更改」快捷入口
                    onOpenCommandCenter = { navController.navigate(Routes.COMMAND_CENTER) },
                    onOpenFiles = { navController.navigate(Routes.FILES_TREE) },
                    onOpenChanges = { navController.navigate(Routes.FILES) },
                )
            }
            // 文件页（Diff 审查根 → 目录树 → 文件预览；支持 P-08 从活跃会话进入时一键「引用到对话 (@)」回填草稿并弹回会话）
            composable(Routes.FILES) { backStackEntry ->
                val sourceArg = backStackEntry.arguments?.getString("source")
                val sessionIdArg = backStackEntry.arguments?.getString("sessionId")
                val backStackChatId: String? = androidx.compose.runtime.remember(backStackEntry) {
                    runCatching { navController.getBackStackEntry(Routes.CHAT) }
                        .getOrNull()
                        ?.arguments
                        ?.getString("sessionId")
                        ?.takeIf { it.isNotBlank() }
                }
                val mentionCallback: ((String) -> Unit)? = if (backStackChatId != null) {
                    { mentionToken: String ->
                        ChatMentionHandoffBox.deposit(backStackChatId, mentionToken)
                        navController.popBackStack(Routes.CHAT, inclusive = false)
                    }
                } else {
                    null
                }
                FilesScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    onOpenTree = { navController.navigate(Routes.FILES_TREE) },
                    initialSource =
                        cn.zhupi.android.app.ui.screen.DiffSource.entries
                            .firstOrNull { it.id == sourceArg },
                    initialSessionId = sessionIdArg,
                    onMentionToChat = mentionCallback,
                )
            }
            composable(Routes.FILES_TREE) { backStackEntry ->
                val backStackChatId: String? = androidx.compose.runtime.remember(backStackEntry) {
                    runCatching { navController.getBackStackEntry(Routes.CHAT) }
                        .getOrNull()
                        ?.arguments
                        ?.getString("sessionId")
                        ?.takeIf { it.isNotBlank() }
                }
                val mentionCallback: ((String) -> Unit)? = if (backStackChatId != null) {
                    { mentionToken: String ->
                        ChatMentionHandoffBox.deposit(backStackChatId, mentionToken)
                        navController.popBackStack(Routes.CHAT, inclusive = false)
                    }
                } else {
                    null
                }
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
                    onMentionToChat = mentionCallback,
                )
            }
            composable(Routes.FILES_PREVIEW) { backStackEntry ->
                val path = backStackEntry.arguments?.getString("path").orEmpty()
                val name = backStackEntry.arguments?.getString("name").orEmpty()
                val size = backStackEntry.arguments?.getString("size")?.toLongOrNull()?.takeIf { it >= 0 }
                val backStackChatId: String? = androidx.compose.runtime.remember(backStackEntry) {
                    runCatching { navController.getBackStackEntry(Routes.CHAT) }
                        .getOrNull()
                        ?.arguments
                        ?.getString("sessionId")
                        ?.takeIf { it.isNotBlank() }
                }
                val mentionCallback: ((String) -> Unit)? = if (backStackChatId != null) {
                    { mentionToken: String ->
                        ChatMentionHandoffBox.deposit(backStackChatId, mentionToken)
                        navController.popBackStack(Routes.CHAT, inclusive = false)
                    }
                } else {
                    null
                }
                FilePreviewScreen(
                    session = session,
                    path = path,
                    name = name,
                    size = size,
                    onBack = { navController.popBackStack() },
                    onMentionToChat = mentionCallback,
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
                        navController.navigate(Routes.FILES_TREE)
                    },
                    onOpenCommandCenter = { navController.navigate(Routes.COMMAND_CENTER) },
                    // G24 MCP 待审核「去审核」：直达 capability/mcp（返回键原路回当前会话）
                    onOpenMcpReview = {
                        navController.navigate(Routes.capability("mcp"))
                    },
                )
            }
            composable(Routes.COMMAND_CENTER) {
                cn.zhupi.android.app.ui.screen.CommandCenterScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                    onOpenChat = { sessionId ->
                        navController.navigate(Routes.chat(sessionId)) { launchSingleTop = true }
                    },
                    onOpenFile = { node ->
                        navController.navigate(
                            Routes.filesPreview(path = node.path, name = node.name, size = node.size?.toLong()),
                        )
                    },
                )
            }
            composable(Routes.BEHAVIOR_SETTINGS) {
                cn.zhupi.android.app.ui.screen.BehaviorSettingsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                )
            }
            // G43 自动归档（setting 频道两键；从归档列表内联块迁出的独立设置子页）
            composable(Routes.AUTO_ARCHIVE) {
                cn.zhupi.android.app.ui.screen.AutoArchiveSettingsScreen(
                    session = session,
                    onBack = { navController.popBackStack() },
                )
            }
            composable(Routes.PENDING_APPROVALS) {
                cn.zhupi.android.app.ui.screen.PendingApprovalsScreen(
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
                    showBack = !showBottomTabs,
                    onOpenLanguage = { navController.navigate(Routes.LANGUAGE) },
                    onOpenUsage = { navController.navigate(Routes.USAGE) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    onOpenArchives = { navController.navigate(Routes.ARCHIVES) },
                    onOpenCapability = { kind -> navController.navigate(Routes.capability(kind)) },
                    onOpenAppearance = { navController.navigate(Routes.APPEARANCE) },
                    onOpenDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                    onOpenDesktopSettings = { navController.navigate(Routes.DESKTOP_SETTINGS) },
                    onOpenBehavior = { navController.navigate(Routes.BEHAVIOR_SETTINGS) },
                    onOpenAutoArchive = { navController.navigate(Routes.AUTO_ARCHIVE) },
                    onOpenAutomations = { navController.navigate(Routes.AUTOMATIONS) },
                    onOpenSubagents = { navController.navigate(Routes.SUBAGENTS) },
                    onOpenHooks = { navController.navigate(Routes.HOOKS) },
                    onOpenProjects = { navController.navigate(Routes.PROJECTS) },
                    onOpenLogin = { navController.navigate(Routes.LOGIN) },
                    onOpenDevices = { navController.navigate(Routes.DEVICES) },
                    onOpenConnect = {
                        navController.navigate(Routes.CONNECT) { launchSingleTop = true }
                    },
                )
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
                    onOpenChat = { id ->
                        navController.navigate(Routes.chat(id)) {
                            launchSingleTop = true
                        }
                    },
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
                        navController.navigate(Routes.CONNECT) { launchSingleTop = true }
                    },
                )
            }
        }
        } // R1 Scaffold 闭合
        if (gateActive) {
            cn.zhupi.android.app.ui.screen.ReconnectGateScreen(
                session = session,
                mode = mode,
                onBrowseOffline = { allowOfflineBrowsing = true },
                onOpenLogin = {
                    navController.navigate(Routes.LOGIN) { launchSingleTop = true }
                },
                onScanPair = {
                    navController.navigate(Routes.SCAN) { launchSingleTop = true }
                },
                onSwitchComputer = {
                    val targetRoute = if (session.isLoggedIn) Routes.DEVICES else Routes.CONNECT
                    navController.navigate(targetRoute) { launchSingleTop = true }
                },
            )
        }
        versionMismatch?.let { desktopVersion ->
            ZhupiVersionNoticeOverlay(
                desktopVersion = desktopVersion,
                onReload = {
                    session.confirmVersionReload()
                    uiScope.launch { session.reconnect() }
                },
            )
        }
        val activeWakeCount = wakeBannerCount
        if (!gateActive && mode is AppSession.Mode.Connected && activeWakeCount != null && activeWakeCount > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(
                        top = cn.zhupi.android.app.ui.theme.ZhupiSpacing.sm,
                        start = cn.zhupi.android.app.ui.theme.ZhupiSpacing.lg,
                        end = cn.zhupi.android.app.ui.theme.ZhupiSpacing.lg,
                    ),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(999.dp))
                        .background(cn.zhupi.android.app.ui.theme.ZhupiBgElevated)
                        .border(
                            1.dp,
                            cn.zhupi.android.app.ui.theme.ZhupiSeal.copy(alpha = cn.zhupi.android.app.ui.theme.ZhupiAlpha.half),
                            androidx.compose.foundation.shape.RoundedCornerShape(999.dp),
                        ),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(cn.zhupi.android.app.ui.theme.ZhupiSpacing.sm),
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clickable {
                                wakeBannerCount = null
                                navController.navigate(Routes.PENDING_APPROVALS) {
                                    popUpTo(Routes.SESSIONS) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                            .padding(
                                start = cn.zhupi.android.app.ui.theme.ZhupiSpacing.md,
                                end = cn.zhupi.android.app.ui.theme.ZhupiSpacing.sm,
                            )
                            .testTag("00-wake-approvals-banner"),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(
                                    cn.zhupi.android.app.ui.theme.ZhupiSeal,
                                    androidx.compose.foundation.shape.CircleShape,
                                ),
                        )
                        androidx.compose.material3.Text(
                            text = pluralStringResource(R.plurals.wake_pending_approvals_banner_pl, activeWakeCount, activeWakeCount),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = cn.zhupi.android.app.ui.theme.ZhupiText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clickable { wakeBannerCount = null }
                            .testTag("00-wake-approvals-dismiss"),
                    ) {
                        androidx.compose.material3.Text(
                            text = "✕",
                            fontSize = 12.sp,
                            color = cn.zhupi.android.app.ui.theme.ZhupiText3,
                        )
                    }
                }
            }
        }
        } // Box 闭合
    }
}

/** P-12：锁屏/后台回前台或新增待批唤醒横幅判定策略（与 iOS PendingApprovalWakePolicy 同构）。 */
object PendingApprovalWakePolicy {
    fun shouldPresentOnForegroundReturn(
        pendingCount: Int,
        currentRouteName: String?,
        activeChatSessionId: String?,
        pendingSessionIds: Set<String>,
    ): Boolean {
        if (pendingCount <= 0 || currentRouteName == Routes.PENDING_APPROVALS) return false
        if (activeChatSessionId != null &&
            pendingSessionIds.size == 1 &&
            activeChatSessionId in pendingSessionIds
        ) {
            return false
        }
        return true
    }

    fun shouldPresentOnCountChange(
        previousCount: Int?,
        newCount: Int,
        currentRouteName: String?,
        activeChatSessionId: String?,
        pendingSessionIds: Set<String>,
    ): Boolean {
        if (previousCount == null || newCount <= previousCount) return false
        return shouldPresentOnForegroundReturn(
            pendingCount = newCount,
            currentRouteName = currentRouteName,
            activeChatSessionId = activeChatSessionId,
            pendingSessionIds = pendingSessionIds,
        )
    }
}

@Composable
private fun ZhupiConnectionBanner(
    session: AppSession,
    mode: AppSession.Mode,
    onAction: () -> Unit,
) {
    // F-1：掉线自动重连中（离线缓存浏览 / 连接流程路由下门页不接管时由此横幅交代进度）
    val autoReconnecting by session.isAutoReconnecting.collectAsStateWithLifecycle()
    val autoReconnectAttempt by session.autoReconnectAttempt.collectAsStateWithLifecycle()
    val (icon, tint, title, detail, action, tag) = when (mode) {
        is AppSession.Mode.Connecting -> if (autoReconnecting) {
            BannerSpec(
                Icons.Outlined.Sync,
                cn.zhupi.android.app.ui.theme.ZhupiOrange,
                stringResource(R.string.gate_auto_reconnecting),
                stringResource(
                    R.string.gate_auto_reconnecting_progress_fmt,
                    autoReconnectAttempt,
                    session.autoReconnectMax,
                    mode.server.displayTitle(),
                ),
                stringResource(R.string.action_cancel),
                "13-banner-reconnecting",
            )
        } else {
            BannerSpec(
                Icons.Outlined.Sync,
                cn.zhupi.android.app.ui.theme.ZhupiAccent,
                stringResource(R.string.conn_banner_connecting),
                mode.server.displayTitle(),
                stringResource(R.string.action_cancel),
                "13-banner-connecting",
            )
        }
        is AppSession.Mode.ConnectFailed -> BannerSpec(
            Icons.Outlined.WarningAmber,
            cn.zhupi.android.app.ui.theme.ZhupiRed,
            stringResource(R.string.conn_banner_failed),
            (mode.error as? cn.zhupi.android.connection.ConnectError)?.let { stringResource(it.friendlyLineRes()) }
                ?: mode.server.displayTitle(),
            stringResource(R.string.state_action_retry),
            "13-banner-connection",
        )
        is AppSession.Mode.Disconnected -> BannerSpec(
            Icons.Outlined.WarningAmber,
            cn.zhupi.android.app.ui.theme.ZhupiOrange,
            stringResource(R.string.conn_banner_disconnected),
            mode.server.displayTitle(),
            stringResource(R.string.conn_banner_reconnect),
            "13-banner-connection",
        )
        else -> return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(cn.zhupi.android.app.ui.theme.ZhupiTabbarBg)
            .testTag(tag),
    ) {
        HorizontalDivider(
            thickness = 1.dp,
            color = tint.copy(alpha = cn.zhupi.android.app.ui.theme.ZhupiAlpha.half),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = cn.zhupi.android.app.ui.theme.ZhupiSpacing.md,
                    end = cn.zhupi.android.app.ui.theme.ZhupiSpacing.xs,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(cn.zhupi.android.app.ui.theme.ZhupiSpacing.sm),
        ) {
            androidx.compose.material3.Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                androidx.compose.material3.Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cn.zhupi.android.app.ui.theme.ZhupiText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                androidx.compose.material3.Text(
                    text = detail,
                    fontSize = 11.sp,
                    color = cn.zhupi.android.app.ui.theme.ZhupiText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .heightIn(min = 44.dp)
                    .clickable(onClick = onAction)
                    .padding(horizontal = cn.zhupi.android.app.ui.theme.ZhupiSpacing.sm),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.Text(
                    text = action,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = cn.zhupi.android.app.ui.theme.ZhupiAccent,
                )
            }
        }
    }
}

private data class BannerSpec(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val tint: Color,
    val title: String,
    val detail: String,
    val action: String,
    val tag: String,
)

@Composable
private fun ZhupiVersionNoticeOverlay(
    desktopVersion: String,
    onReload: () -> Unit,
) {
    val blockInteraction = androidx.compose.runtime.remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = cn.zhupi.android.app.ui.theme.ZhupiAlpha.half))
            .clickable(
                interactionSource = blockInteraction,
                indication = null,
                onClick = { /* 阻断式：点遮罩不关闭 */ },
            )
            .padding(horizontal = cn.zhupi.android.app.ui.theme.ZhupiSpacing.lg)
            .testTag("08-version-notice"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 340.dp)
                .fillMaxWidth()
                .clip(cn.zhupi.android.app.ui.theme.ZhupiRadius.large)
                .background(cn.zhupi.android.app.ui.theme.ZhupiBgElevated)
                .padding(cn.zhupi.android.app.ui.theme.ZhupiSpacing.xl),
            verticalArrangement = Arrangement.spacedBy(cn.zhupi.android.app.ui.theme.ZhupiSpacing.md),
        ) {
            androidx.compose.material3.Text(
                text = stringResource(cn.zhupi.android.app.R.string.version_notice_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = cn.zhupi.android.app.ui.theme.ZhupiText,
            )
            androidx.compose.material3.Text(
                text = stringResource(cn.zhupi.android.app.R.string.version_notice_body, desktopVersion),
                fontSize = 13.sp,
                color = cn.zhupi.android.app.ui.theme.ZhupiText2,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                Button(
                    onClick = onReload,
                    shape = cn.zhupi.android.app.ui.theme.ZhupiRadius.medium,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = cn.zhupi.android.app.ui.theme.ZhupiAccent,
                        contentColor = cn.zhupi.android.app.ui.theme.ZhupiOnAccent,
                    ),
                    modifier = Modifier
                        .heightIn(min = 44.dp)
                        .testTag("08-version-reload"),
                ) {
                    androidx.compose.material3.Text(
                        text = stringResource(cn.zhupi.android.app.R.string.version_notice_reload),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}
