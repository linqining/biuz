package cn.zhupi.android.connection

import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.store.EmptyConversationStore
import cn.zhupi.android.store.EmptyFileStore
import cn.zhupi.android.store.EmptyTaskStore
import cn.zhupi.android.store.RemoteTaskStore
import cn.zhupi.android.teststub.E2EStubServer
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * AppSession 装配层验收（iOS AppSession.swift 直译面）：
 * ① 服务器注册表语义（iOS ServerRegistry upsert 队首插入/remove 清 selected/selectedServer）；
 * ② bootstrap.tasks → 工作区派生（workspaceIdentity trim/补身/去重保序）；
 * ③ 装配生命周期（iOS 装配策略三段直译）：未连接 = Empty 三件 → 连接成功 = 真实 Store
 *    装配 + epoch+1 + 注册表收口 → 断线保留最后快照（不 teardown，iOS 13-③）→
 *    连接失败 = ConnectFailed + teardown 回 Empty（epoch 续增，换源重绑）；
 * ④ 冷启动 bootstrap（已存服务器 → 自动重连；未配置 → demo）；
 * ⑤ 中继配置连接诚实失败（M6 前不伪装局域网建链）。
 */
class AppSessionAssemblyTest {

    // MARK: ① ServerRegistry 语义（iOS KeychainStore.swift:166-232 直译面）

    @Test
    fun serverRegistry_upsertInsertsAtHead_removeClearsSelected() {
        val persistence = InMemoryServerRegistryPersistence()
        val registry = ServerRegistry(persistence)
        val lan = ServerConfig(id = "lan", name = null, host = "192.168.1.24", port = 3030, useTLS = false, token = "t1")
        val other = ServerConfig(id = "other", name = null, host = "10.0.0.2", port = 3030, useTLS = false, token = "")

        assertEquals(emptyList(), registry.servers)
        assertNull(registry.selectedServer)

        registry.upsert(lan)
        registry.upsert(other)
        // 新服务器插入队首（最近连接优先，iOS `insert(config, at: 0)`）
        assertEquals(listOf(other, lan), registry.servers)

        // 已在册按 id 原位更新（不换位）
        registry.upsert(lan.copy(token = "t2"))
        assertEquals(listOf(other, lan.copy(token = "t2")), registry.servers)

        registry.selectedServerId = "other"
        assertEquals(other, registry.selectedServer)

        // remove 清选中态（iOS remove :196-204）
        registry.remove("other")
        assertEquals(listOf(lan.copy(token = "t2")), registry.servers)
        assertNull(registry.selectedServerId)

        // clear（E2E 复位面）
        registry.clear()
        assertEquals(emptyList(), registry.servers)
    }

    /**
     * 注册表变更代数（2026-11-27 用户报「扫码添加另一台设备没有添加到设备列表」根因之二）。
     *
     * `servers` 是持久化直读计算属性，Compose 观察不到；页面以 revision 作重组键，
     * 故每次写面动作都必须 bump——少一处就少一次刷新。
     */
    @Test
    fun serverRegistry_revisionBumpsOnEveryWrite() {
        val registry = ServerRegistry(InMemoryServerRegistryPersistence())
        val base = registry.revision.value
        val a = ServerConfig(id = "a", name = null, host = "192.168.1.5", port = 3030, useTLS = false, token = "t")
        val b = ServerConfig(id = "b", name = null, host = "192.168.1.6", port = 3030, useTLS = false, token = "t")

        registry.upsert(a)
        assertEquals(base + 1, registry.revision.value, "upsert 新增应 bump（扫码落册 → 设备页须刷新）")
        registry.upsert(a.copy(token = "t2"))
        assertEquals(base + 2, registry.revision.value, "upsert 原位更新也应 bump（名称回填/令牌更新）")
        registry.selectedServerId = "a"
        assertEquals(base + 3, registry.revision.value, "选中台变化 bump（身份行设备名跟随）")
        registry.remove("b")
        assertEquals(base + 4, registry.revision.value, "remove 应 bump（删除后列表即时消失）")
        registry.clear()
        assertEquals(base + 5, registry.revision.value, "clear 应 bump（E2E 复位）")
    }

    /**
     * 连接前置写入注册表（2026-11-27 用户报「扫码添加另一台设备没有添加到设备列表」根因之一）。
     *
     * iOS 在各连接入口「先 upsert 再连」（ScanView:239 / ConnectFlowView:752 /
     * connectRelayLink:569）；Android 此前只在连接成功分支回写，扫码得到的局域网设备
     * 一旦连接失败就彻底不落册——设备页自然看不到它。本用例锁死「失败也保留」。
     */
    @Test
    fun connect_upsertsBeforeAttempt_deviceKeptWhenConnectFails(): Unit = runBlocking {
        val persistence = InMemoryServerRegistryPersistence()
        val session = AppSession(registryPersistence = persistence)
        // 回环死端口：必然连接失败，且非中继（不走 2s+4s 退避，用例够快）
        val dead = ServerConfig(
            id = "scanned-lan", name = null, host = "127.0.0.1", port = 1, useTLS = false, token = "",
        )
        try {
            session.connect(dead)
            assertTrue(
                session.mode.value is AppSession.Mode.ConnectFailed,
                "死端口应如实失败，实际：${session.mode.value}",
            )
            // 关键断言：失败设备仍在册（设备页「本机已配对」据此渲染）
            assertNotNull(
                persistence.loadServers().firstOrNull { it.id == "scanned-lan" },
                "连接失败也必须保留设备记录（iOS 先 upsert 再连同口径），实际在册：${persistence.loadServers()}",
            )
            assertEquals("scanned-lan", session.savedServer?.id, "savedServer 应指向刚扫入的设备")
        } finally {
            session.connection.disconnect()
        }
    }

    /**
     * 删除闲置设备不得掐断当前连接（2026-11-27 复现缺陷）。
     *
     * 设备页「本机已配对」列出多台后：删掉一台**没在用**的记录，正在连的那台也被
     * 断开（原 deleteServer 无条件 disconnect + teardown + 落 Demo）。iOS 同缺陷，
     * 双端同修——本用例锁住「删别的只清册，mode/Store 不动」。
     */
    @Test
    fun deleteServer_idleRecord_keepsActiveConnection(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val persistence = InMemoryServerRegistryPersistence()
        val active = ServerConfig("active", null, "127.0.0.1", port, false, "")
        val idle = ServerConfig("idle", null, "192.168.1.9", 3030, false, "tok")
        persistence.saveServers(listOf(active, idle))
        persistence.saveSelectedId(active.id)
        val session = AppSession(registryPersistence = persistence)
        try {
            session.bootstrap()
            assertTrue(session.mode.value is AppSession.Mode.Connected, "前置：应已连上替身")
            val surfaceBefore = session.storeSurface.value

            session.deleteServer(idle)
            // ① 记录清掉；② 连接态与 Store 快照原样保留
            // （断言只比 id：连接成功会回填 name/lastConnectedAt，那部分是正确行为）
            assertEquals(
                listOf(active.id),
                persistence.loadServers().map { it.id },
                "只应删掉闲置记录",
            )
            assertTrue(
                session.mode.value is AppSession.Mode.Connected,
                "删闲置记录不得断开当前连接，实际：${session.mode.value}",
            )
            assertEquals(surfaceBefore, session.storeSurface.value, "Store 快照不得 teardown")

            // 对照：删当前连接那台才断连落 Demo
            session.deleteServer(active)
            assertEquals(emptyList<ServerConfig>(), persistence.loadServers())
            assertEquals(AppSession.Mode.Demo, session.mode.value, "删当前连接应落 Demo")
        } finally {
            session.connection.disconnect()
            server.stop()
        }
    }

    /**
     * 已连接态调用 cancelConnecting 不得落 Demo（2026-12-20 双端同步，iOS 走查根修同构）：
     * 已连接时从设置进入「添加服务器 / 更新令牌」流程页再取消——没有在途连接可取消，
     * mode 与 Store 快照必须原样保留（此前落 else 分支 → Demo，根页退回未配对引导页）。
     */
    @Test
    fun cancelConnecting_whileConnected_keepsConnection(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val persistence = InMemoryServerRegistryPersistence()
        persistence.saveServers(listOf(ServerConfig("active", null, "127.0.0.1", port, false, "")))
        persistence.saveSelectedId("active")
        val session = AppSession(registryPersistence = persistence)
        try {
            session.bootstrap()
            assertTrue(session.mode.value is AppSession.Mode.Connected, "前置：应已连上替身")
            val surfaceBefore = session.storeSurface.value

            session.cancelConnecting()

            assertTrue(
                session.mode.value is AppSession.Mode.Connected,
                "已连接态取消连接不得改变 mode，实际：${session.mode.value}",
            )
            assertEquals(surfaceBefore, session.storeSurface.value, "Store 快照不得 teardown")
            // 连接层同样必须保住：此前 connection.cancelConnecting() 无条件 teardown →
            // mode 报 Connected 而 state=Idle（假连接，iOS 2026-12-20 走查第 3 轮实证）
            assertTrue(
                session.connection.isActive,
                "已连接态取消连接不得 teardown 传输（假连接），实际 state：${session.connection.state.value}",
            )
        } finally {
            session.connection.disconnect()
            server.stop()
        }
    }

    // MARK: ② bootstrap.tasks → 工作区派生（iOS deriveBootstrapWorkspaces :1264-1286 直译面）    @Test
    fun deriveBootstrapWorkspaces_identityTrimBackfillAndOrder() {
        val tasks = JSONValue.parse(
            """
            [
              {"taskId":"t1","workspacePath":"/a/b","workspaceIdentity":" id-1 ","title":"x"},
              {"taskId":"t2","workspacePath":"/a/b","title":"y"},
              {"taskId":"t3","workspacePath":"/a/c","workspaceIdentity":"   "},
              {"taskId":"t4","title":"no path"},
              {"taskId":"t5","workspacePath":"","title":"empty path"},
              {"taskId":"t6","workspacePath":"/a/b","workspaceIdentity":" id-2 "}
            ]
            """.trimIndent(),
        )
        val workspaces = AppSession.deriveBootstrapWorkspaces(tasks)
        // 按 path 去重保序；无 path/空 path 行剔除
        assertEquals(listOf("/a/b", "/a/c"), workspaces.map { it.path })
        // label 取路径末段；identity trim 后生效，多行补首个非空身份
        assertEquals("id-1", workspaces[0].workspaceIdentity)
        assertEquals("b", workspaces[0].label)
        // 纯空白 identity 视为缺席（不回填）
        assertNull(workspaces[1].workspaceIdentity)
        assertEquals("c", workspaces[1].label)

        // 非 tasks JSON → 空清单（iOS guard let items else return []）
        assertEquals(emptyList(), AppSession.deriveBootstrapWorkspaces(JSONValue.Str("not-array")))
        assertEquals(emptyList(), AppSession.deriveBootstrapWorkspaces(null))
    }

    // MARK: ③+④ 装配生命周期 + 冷启动（对替身走真实五步连接）

    @Test
    fun assembly_bootstrapConnect_dropKeepsSnapshot_failureTeardowns(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val persistence = InMemoryServerRegistryPersistence()
        val session = AppSession(registryPersistence = persistence)
        val diags = ConcurrentHashMap<String, String>()
        session.diagListener = { key, value -> diags[key] = value }
        try {
            // 未连接态 = Empty 三件（红线：无 Mock；Empty 读空写如实失败）
            assertEquals(AppSession.Mode.Demo, session.mode.value)
            assertEquals(0, session.storeSurface.value.epoch)
            assertTrue(session.storeSurface.value.conversation is EmptyConversationStore)
            assertTrue(session.storeSurface.value.task is EmptyTaskStore)
            assertTrue(session.storeSurface.value.file is EmptyFileStore)
            assertNull(session.storeSurface.value.sessionsIndex)

            // 冷启动装配（iOS bootstrap 同序）：已存服务器 → 自动重连（先装配 Store 再切 mode）
            val config = ServerConfig(id = "e2e", name = null, host = "127.0.0.1", port = port, useTLS = false, token = "")
            persistence.saveServers(listOf(config))
            persistence.saveSelectedId(config.id)
            session.bootstrap()
            assertTrue(session.mode.value is AppSession.Mode.Connected, "冷启自动重连应成功，实际：${session.mode.value}")
            val surface1 = session.storeSurface.value
            assertEquals(1, surface1.epoch)
            assertTrue(surface1.task is RemoteTaskStore, "连接态任务 Store 应为真实实现")
            assertTrue(surface1.sessionsIndex != null, "连接态应装配 sessions-index 订阅面")
            assertEquals(server.workspacePath, surface1.workspace?.path)
            assertTrue(surface1.conversation !is EmptyConversationStore, "连接态会话列表直供订阅面")
            // 注册表收口（iOS connectToSaved 成功分支：lastConnectedAt/name 回填 + selected）
            assertEquals("e2e", persistence.loadSelectedId())
            val registered = persistence.loadServers().first { it.id == "e2e" }
            assertNotNull(registered.lastConnectedAt)
            // F-2：mode 持有的必须是连接成功的落点服务器（与注册表同一份）——掉线门页「上次连接」
            // 只读 mode 里的服务器；此前 mode 拿的是连接前的旧对象 → 门页显示上上次的连接时间
            val landed = (session.mode.value as AppSession.Mode.Connected).server
            assertEquals(registered.lastConnectedAt, landed.lastConnectedAt, "mode 应带本次连接时间")
            assertEquals(registered.name, landed.name, "mode 与注册表的名称回填应为同一份")
            assertTrue(diags.containsKey("diag.assemble"), "装配诊断应落账：${diags.keys}")
            assertTrue(diags.containsKey("diag.lastConnect"))

            // 断线回落（iOS 13-③）：曾连接后通道中断 → 先 Disconnected 随即进入 6 次退避自动重连
            // （F-1：mode=Connecting + isAutoReconnecting），Store 快照保留（不 teardown）
            server.stop()
            awaitUntil("掉线自动重连启动") { session.isAutoReconnecting.value }
            assertTrue(
                session.mode.value is AppSession.Mode.Connecting,
                "F-1：掉线后应进入自动重连（mode=Connecting），实际：${session.mode.value}",
            )
            assertEquals(surface1, session.storeSurface.value, "断线保留最后快照（同 Store 实例同 epoch）")
            // F-2：掉线门页拿到的服务器仍带本次连接时间（不是上上次的）
            assertEquals(
                registered.lastConnectedAt,
                (session.mode.value as AppSession.Mode.Connecting).server.lastConnectedAt,
                "掉线后门页的服务器应保留本次连接时间",
            )

            // 手动 connect 接管：自动重连让位；桌面已停 → ConnectFailed + teardown 回 Empty + epoch 续增
            session.connect(ServerConfig(id = "e2e", name = null, host = "127.0.0.1", port = port, useTLS = false, token = ""))
            val failed = session.mode.value
            assertTrue(failed is AppSession.Mode.ConnectFailed, "桌面已停连接应失败，实际：$failed")
            assertTrue(session.storeSurface.value.conversation is EmptyConversationStore, "失败态回 Empty 三件")
            assertTrue(session.storeSurface.value.task is EmptyTaskStore)
            assertTrue(session.storeSurface.value.sessionsIndex == null)
            assertEquals(2, session.storeSurface.value.epoch, "teardown epoch +1 驱动 UI 换源重绑")
            assertTrue(diags["diag.lastConnect"]?.startsWith("failed:") == true)
        } finally {
            session.connection.disconnect()
            server.stop()
        }
    }

    // MARK: ⑤ 中继配置连接：诚实失败（M6 前不伪装建链；2s/4s 退避重试两轮后 ConnectFailed）

    @Test
    fun relayConfig_unreachable_failsHonestlyWithBackoff(): Unit = runBlocking {
        // 2026-10-10 M6 起中继配置走真实建链（connectOnce 中继分派）——本用例改验
        // 「不可达端点 → 如实失败 + iOS 同款 2s+4s 退避走满」，端点固定回环死端口
        // （不依赖外网/真中继可达性；曾指 wss://zcode.z.ai 对真端点发起连接，非离线口径）
        val session = AppSession(registryPersistence = InMemoryServerRegistryPersistence())
        val link = cn.zhupi.android.protocol.ConnectURLParser.parseRelayLink(
            "https://zcode.z.ai/remote/v4?sid=d_test&hash=abc%3D&t=1&mid=mid-1&name=MacBook",
        ) ?: return@runBlocking fail("配对链接应可解析")
        val config = ServerConfig(
            id = "relay", name = null, host = "127.0.0.1", port = 1, useTLS = false, token = "",
            relay = link.copy(wssURL = "ws://127.0.0.1:1/ws"),
        )
        val started = System.currentTimeMillis()
        session.connect(config)
        val elapsed = System.currentTimeMillis() - started
        val mode = session.mode.value
        assertTrue(mode is AppSession.Mode.ConnectFailed, "不可达中继应如实失败，实际：$mode")
        val error = (mode as AppSession.Mode.ConnectFailed).error
        assertTrue(error is ConnectError.Transport, "失败形态为 Transport 携建链拒因，实际：$error")
        // iOS 中继瞬断退避（2s+4s）在此同样走满——不快失败也不伪装成功
        assertTrue(elapsed >= 6_000, "中继退避重试两轮应 ≥6s，实际 ${elapsed}ms")
        assertTrue(session.storeSurface.value.conversation is EmptyConversationStore, "失败态 = Empty 三件")
    }

    // MARK: ⑥ 存活探测与重连单飞（2026-12-20 Android 模拟器走查根修回归门）
    //
    // 走查实拍链路：根宿主生命周期观察者随路由变化反复重建（新观察者注册时框架补发
    // ON_START）= 每次切页一次存活探测；探测 catch 一律重连（替身未实现 listSessions →
    // 每必 fault）；两次重连重叠互相 disconnect/teardown → 健康连接被掐断落「连不上
    // 电脑」门页。三条修复各配一扇门：fault ≠ 死连接 / 传输失败仍重连 / 并发重连单飞。

    private fun connectedSession(server: E2EStubServer, port: Int): AppSession {
        val persistence = InMemoryServerRegistryPersistence()
        persistence.saveServers(listOf(ServerConfig("active", null, "127.0.0.1", port, false, "")))
        persistence.saveSelectedId("active")
        return AppSession(registryPersistence = persistence).also { session ->
            runBlocking { session.bootstrap() }
            assertTrue(session.mode.value is AppSession.Mode.Connected, "前置：应已连上替身")
        }
    }

    /** 服务端 fault 回执（替身未实现 listSessions）= 连接健在：探测返回 true 且不重连换 Store。 */
    @Test
    fun probe_serverFault_isAlive_keepsConnection(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val session = connectedSession(server, port)
        try {
            val surfaceBefore = session.storeSurface.value

            val alive = session.probeAndRecoverIfNeeded()

            assertTrue(alive, "服务端 fault 回执 = 连接健在，探测应返回 true")
            assertTrue(
                session.mode.value is AppSession.Mode.Connected,
                "fault 不得触发重连，实际 mode：${session.mode.value}",
            )
            assertEquals(surfaceBefore, session.storeSurface.value, "fault 不得重连换 Store")
        } finally {
            session.connection.disconnect()
            server.stop()
        }
    }

    /** 传输层失败（未连接 / 超时 / 连接关闭）仍是死连接：探测触发重连并恢复已连接。 */
    @Test
    fun probe_transportFailure_triggersReconnect(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val session = connectedSession(server, port)
        try {
            // 传输被掐而 mode 仍 Connected = 真机「后台回来半开连接」的等价态
            session.connection.disconnect()

            val recovered = session.probeAndRecoverIfNeeded()

            kotlin.test.assertFalse(recovered, "传输失败应触发重连")
            assertTrue(
                session.mode.value is AppSession.Mode.Connected,
                "重连后应恢复已连接，实际 mode：${session.mode.value}",
            )
            assertTrue(session.connection.isActive, "重连后传输应健在")
        } finally {
            session.connection.disconnect()
            server.stop()
        }
    }

    /** 并发重连必须合并为单飞：终态仍是已连接（修前两次 connect 重叠互相 teardown）。 */
    @Test
    fun reconnect_concurrentCalls_coalesceToSingleFlight(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val session = connectedSession(server, port)
        try {
            val jobs = (1..3).map { launch(kotlinx.coroutines.Dispatchers.Default) { session.reconnect() } }
            jobs.forEach { it.join() }

            assertTrue(
                session.mode.value is AppSession.Mode.Connected,
                "并发重连必须单飞合并，终态仍已连接，实际 mode：${session.mode.value}",
            )
            assertTrue(session.connection.isActive, "单飞重连后传输应健在")
        } finally {
            session.connection.disconnect()
            server.stop()
        }
    }

    // MARK: F-1 掉线自动重连 + 网络恢复触发（iOS startAutoReconnect / cancelAutoReconnect 同构）

    /** 掉线后桌面在同端口回来：自动重连（不靠手动）恢复已连接，且不计连败。 */
    @Test
    fun autoReconnect_recoversWhenDesktopReturns(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val persistence = InMemoryServerRegistryPersistence()
        persistence.saveServers(listOf(ServerConfig("e2e", null, "127.0.0.1", port, false, "")))
        persistence.saveSelectedId("e2e")
        val session = AppSession(
            registryPersistence = persistence,
            autoReconnectDelaysMs = longArrayOf(0, 300, 300, 300),
        )
        try {
            session.bootstrap()
            assertTrue(session.mode.value is AppSession.Mode.Connected, "前置：应已连上替身")
            val surface1 = session.storeSurface.value

            server.stop()
            awaitUntil("自动重连启动") { session.isAutoReconnecting.value }
            assertEquals(surface1, session.storeSurface.value, "自动重连期间快照保留")
            // 桌面回来（同端口重启）：后续尝试应自行恢复
            server.start(port)
            awaitUntil("自动重连恢复") {
                session.mode.value is AppSession.Mode.Connected && !session.isAutoReconnecting.value
            }
            assertTrue(session.connection.isActive, "自动重连后传输应健在")
            assertEquals(0, session.autoReconnectAttempt.value, "恢复后进度复位")
            assertEquals(0, session.consecutiveConnectFailures, "自动尝试不计连败")
            assertTrue(
                session.storeSurface.value.conversation !is EmptyConversationStore,
                "恢复后应重新装配真实 Store",
            )
        } finally {
            session.cancelAutoReconnect()
            session.connection.disconnect()
            server.stop()
        }
    }

    /**
     * 自动重连耗尽：回 Disconnected（快照保留、不计连败、带末次原因）；网络恢复再触发一轮
     * （10s 节流）；取消后不再自动尝试；ConnectFailed（从未连上）不在网络恢复触发面。
     */
    @Test
    fun autoReconnect_exhausts_networkRestoredRetriggers_cancelStops(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val persistence = InMemoryServerRegistryPersistence()
        persistence.saveServers(listOf(ServerConfig("e2e", null, "127.0.0.1", port, false, "")))
        persistence.saveSelectedId("e2e")
        var clock = 0L
        val session = AppSession(
            registryPersistence = persistence,
            autoReconnectDelaysMs = longArrayOf(0, 60, 60),
            autoReconnectClock = { clock },
        )
        try {
            session.bootstrap()
            assertTrue(session.mode.value is AppSession.Mode.Connected, "前置：应已连上替身")
            val surface1 = session.storeSurface.value

            server.stop()
            awaitUntil("自动重连启动") { session.isAutoReconnecting.value }
            awaitUntil("自动重连耗尽") { session.mode.value is AppSession.Mode.Disconnected }
            kotlin.test.assertFalse(session.isAutoReconnecting.value, "耗尽后应退出自动重连态")
            assertEquals(surface1, session.storeSurface.value, "耗尽不 teardown：快照保留")
            assertEquals(0, session.consecutiveConnectFailures, "自动尝试不计连败（不触发换路 sheet）")
            assertNotNull(session.lastAutoReconnectError.value, "耗尽后带末次失败原因")

            // 节流窗口内不重复触发；时钟过窗后网络恢复 → 再起一轮
            kotlin.test.assertFalse(session.onNetworkRestored(), "10s 节流窗口内不重复触发")
            clock += 10_001
            assertTrue(session.onNetworkRestored(), "网络恢复应触发一轮自动重连")
            assertTrue(session.isAutoReconnecting.value)
            assertTrue(session.mode.value is AppSession.Mode.Connecting)
            assertEquals(surface1, session.storeSurface.value, "再触发期间快照保留")

            // 取消：循环停下、落 Disconnected，之后不得再自动尝试
            session.cancelConnecting()
            kotlin.test.assertFalse(session.isAutoReconnecting.value)
            assertTrue(
                session.mode.value is AppSession.Mode.Disconnected,
                "取消后应回断线态，实际：${session.mode.value}",
            )
            Thread.sleep(500) // 远超 3 × 60ms 退避
            assertTrue(
                session.mode.value is AppSession.Mode.Disconnected,
                "取消后不得再自动重连，实际：${session.mode.value}",
            )
            assertEquals(0, session.autoReconnectAttempt.value)
            kotlin.test.assertFalse(session.connection.isActive, "取消后不应留有活传输")
            assertEquals(surface1, session.storeSurface.value, "取消不丢快照")

            // 从未连上的 ConnectFailed 不在网络恢复触发面
            session.connect(ServerConfig("e2e", null, "127.0.0.1", port, false, ""))
            assertTrue(session.mode.value is AppSession.Mode.ConnectFailed, "前置：桌面已停应失败")
            clock += 60_000
            kotlin.test.assertFalse(session.onNetworkRestored(), "ConnectFailed 不触发")
            assertTrue(session.mode.value is AppSession.Mode.ConnectFailed)
        } finally {
            session.cancelAutoReconnect()
            session.connection.disconnect()
            server.stop()
        }
    }

    /**
     * 「自动重连失败」原因不串场：新一轮自动重连启动即清上一轮原因（循环期间门页不得显示
     * 「自动重连失败」），手动重连成功的收口（[AppSession.applyConnectSuccess]）同样清零。
     */
    @Test
    fun autoReconnect_failureReasonClearedOnNewRoundAndManualSuccess(): Unit = runBlocking {
        val server = E2EStubServer()
        val port = server.start()
        val persistence = InMemoryServerRegistryPersistence()
        persistence.saveServers(listOf(ServerConfig("e2e", null, "127.0.0.1", port, false, "")))
        persistence.saveSelectedId("e2e")
        var clock = 0L
        val session = AppSession(
            registryPersistence = persistence,
            autoReconnectDelaysMs = longArrayOf(0, 60, 60),
            autoReconnectClock = { clock },
        )
        try {
            session.bootstrap()
            assertTrue(session.mode.value is AppSession.Mode.Connected, "前置：应已连上替身")
            assertNull(session.lastAutoReconnectError.value, "已连接态不带自动重连失败原因")

            // 第一轮：耗尽 → 带末次原因
            server.stop()
            awaitUntil("自动重连启动") { session.isAutoReconnecting.value }
            awaitUntil("第一轮耗尽") { session.mode.value is AppSession.Mode.Disconnected }
            assertNotNull(session.lastAutoReconnectError.value, "前置：耗尽后带末次失败原因")

            // 网络恢复再触发：新一轮启动即清旧原因
            clock += 10_001
            assertTrue(session.onNetworkRestored(), "网络恢复应触发一轮自动重连")
            assertNull(session.lastAutoReconnectError.value, "新一轮自动重连启动即清上一轮失败原因")

            // 第二轮耗尽 → 桌面回来 → 手动重连成功 → 收口清零
            awaitUntil("第二轮耗尽") { session.mode.value is AppSession.Mode.Disconnected }
            assertNotNull(session.lastAutoReconnectError.value, "前置：第二轮耗尽后带原因")
            server.start(port)
            session.connect(ServerConfig("e2e", null, "127.0.0.1", port, false, ""))
            assertTrue(
                session.mode.value is AppSession.Mode.Connected,
                "手动重连应成功，实际：${session.mode.value}",
            )
            assertNull(session.lastAutoReconnectError.value, "连接成功收口应清掉自动重连失败原因")
        } finally {
            session.cancelAutoReconnect()
            session.connection.disconnect()
            server.stop()
        }
    }

    // MARK: 夹具

    private fun awaitUntil(description: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "等待超时：$description" }
            Thread.sleep(20)
        }
    }
}
