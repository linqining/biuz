package cn.biuz.android.connection

import cn.biuz.android.protocol.JSONValue
import cn.biuz.android.store.EmptyConversationStore
import cn.biuz.android.store.EmptyFileStore
import cn.biuz.android.store.EmptyTaskStore
import cn.biuz.android.store.RemoteTaskStore
import cn.biuz.android.teststub.E2EStubServer
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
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
            assertNotNull(persistence.loadServers().firstOrNull { it.id == "e2e" }?.lastConnectedAt)
            // 诊断落点（iOS diag.assemble/diag.lastConnect 同名键）
            assertTrue(diags.containsKey("diag.assemble"), "装配诊断应落账：${diags.keys}")
            assertTrue(diags.containsKey("diag.lastConnect"))

            // 断线回落（iOS 13-③）：曾连接后通道中断 → mode=Disconnected，Store 快照保留（不 teardown）
            server.stop()
            awaitUntil("断线回落") { session.mode.value is AppSession.Mode.Disconnected }
            assertEquals(surface1, session.storeSurface.value, "断线保留最后快照（同 Store 实例同 epoch）")

            // 重连失败（桌面已停）→ ConnectFailed + teardown 回 Empty + epoch 续增（换源重绑）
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
        val link = cn.biuz.android.protocol.ConnectURLParser.parseRelayLink(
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

    // MARK: 夹具

    private fun awaitUntil(description: String, timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "等待超时：$description" }
            Thread.sleep(20)
        }
    }
}
