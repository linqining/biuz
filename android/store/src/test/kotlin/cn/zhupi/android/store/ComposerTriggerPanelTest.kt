package cn.zhupi.android.store

import cn.zhupi.android.protocol.EventSubscription
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.RPCChannelTransport
import cn.zhupi.android.protocol.RPCError
import cn.zhupi.android.protocol.RPCValue
import cn.zhupi.android.protocol.V4TopicFrame
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * composer 触发候选面（2026-11-26 web promptInputTriggers 触发面对位）：
 * `$` 技能过滤 / workspace-config slashCommands 投影 / `@` 插件 catalog / `#` searchSessions。
 * 数据源均为手机 allowlist 频道【实证·上游仓 windowHostAttachmentRpcPolicy.ts:21-78】。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ComposerTriggerPanelTest {

    // MARK: `$` 技能过滤（web skillsMentionProvider + skillSourceFilter 同规纯函数）

    @Test
    fun skillFilterKeepsEnabledGlmSourcesAndFoldsDuplicatesByScope() {
        val skills = listOf(
            SkillInfo("glm:workspace:/a/SKILL.md", "review", "工作区版", "/a/SKILL.md", "workspace", true, null),
            SkillInfo("glm:user:/u/SKILL.md", "review", "用户版", "/u/SKILL.md", "user", true, null),
            SkillInfo("glm:plugin:/p/SKILL.md", "review", "插件版", "/p/SKILL.md", "plugin", true, "some-plugin"),
            // 同名折叠：workspace(0) < plugin(1) < user(2)——workspace 优先保留
            SkillInfo("x:other:/b/SKILL.md", "other", "非 glm 源（scope/workspace 不在 .zcode 路径）", "/opt/x/SKILL.md", "workspace", true, null),
            // 路径形态 glm 源（id 无 glm: 前缀也放行）
            SkillInfo("path-only:/c", "pathskill", "路径命中 .zcode/skills", "/home/u/.zcode/skills/pathskill/SKILL.md", "user", true, null),
            // 插件缓存路径
            SkillInfo("cache:/d", "cacheskill", "插件缓存路径", "/root/.zcode/cli/plugins/cache/z/SKILL.md", "user", true, null),
            // disabled 不出现
            SkillInfo("glm:workspace:/e", "disabled", "关停技能", "/e/SKILL.md", "workspace", false, null),
        )
        val filtered = RemoteConversationStore.filterSkillsForMentionPanel(skills)
        // 同名 review 只留 workspace 版
        assertEquals(listOf("review", "pathskill", "cacheskill"), filtered.map { it.name })
        assertEquals("工作区版", filtered.first().description)
        assertTrue(filtered.none { it.name == "other" })
        assertTrue(filtered.none { it.name == "disabled" })
    }

    // MARK: workspace-config 投影（快照/delta 键级整替 + slashCommands 前导斜杠剥离）

    @Test
    fun workspaceConfigFrameProjectsSlashCommandsAndOptions() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val f = TriggerFixture(scope)
        assertNull(f.store.workspaceConfig())

        val snapshot = frame(
            topic = "workspace-config//conn/ws",
            subscriptionId = "sub-wc",
            fromSeq = 0,
            toSeq = 1,
            snapshot = testObj(
                "config" to testObj(
                    "configOptions" to JSONValue.Arr(
                        listOf(
                            testObj(
                                "id" to JSONValue.Str("model"),
                                "name" to JSONValue.Str("模型"),
                                "currentValue" to JSONValue.Str("GLM-5.3"),
                                "options" to JSONValue.Arr(
                                    listOf(testObj("name" to JSONValue.Str("GLM-5.3"))),
                                ),
                            ),
                        ),
                    ),
                    "slashCommands" to JSONValue.Arr(
                        listOf(
                            testObj("name" to JSONValue.Str("/init"), "description" to JSONValue.Str("初始化")),
                            testObj("name" to JSONValue.Str("review"), "description" to JSONValue.Str("代码评审")),
                            testObj("name" to JSONValue.Str("  "), "description" to JSONValue.Str("空名丢弃")),
                        ),
                    ),
                ),
            ),
            deltas = emptyList(),
        )
        f.frameSurface.frameHandlers["workspace-config//conn/ws"]?.invoke(snapshot)
        val info = f.store.workspaceConfig()
        assertEquals(1, info?.options?.size)
        assertEquals(listOf("init", "review"), info?.slashCommands?.map { it.name })
        assertEquals("初始化", info?.slashCommands?.first()?.description)

        // delta config.updated 整体替换（旧 slashCommands 不残留——键级整替绝不深合并）
        val delta = frame(
            topic = "workspace-config//conn/ws",
            subscriptionId = "sub-wc",
            fromSeq = 1,
            toSeq = 2,
            snapshot = null,
            deltas = listOf(
                testObj(
                    "op" to JSONValue.Str("config.updated"),
                    "config" to testObj(
                        "configOptions" to JSONValue.Arr(emptyList()),
                        "slashCommands" to JSONValue.Arr(
                            listOf(testObj("name" to JSONValue.Str("only"), "description" to JSONValue.Str("唯一"))),
                        ),
                    ),
                ),
            ),
        )
        f.frameSurface.frameHandlers["workspace-config//conn/ws"]?.invoke(delta)
        val replaced = f.store.workspaceConfig()
        assertEquals(listOf("only"), replaced?.slashCommands?.map { it.name })
        assertEquals(0, replaced?.options?.size)
    }

    // MARK: `$` skills RPC（skills 频道 list）与 `@` 插件 catalog（zcode-agent）

    @Test
    fun skillsAndPluginCatalogRPC() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val f = TriggerFixture(scope)
        f.transport.skillsReply = testObj(
            "skills" to JSONValue.Arr(
                listOf(
                    testObj(
                        "id" to JSONValue.Str("glm:workspace:/a"),
                        "name" to JSONValue.Str("review"),
                        "description" to JSONValue.Str("评审"),
                        "path" to JSONValue.Str("/a/SKILL.md"),
                        "scope" to JSONValue.Str("workspace"),
                        "enabled" to JSONValue.Bool(true),
                    ),
                    testObj(
                        "id" to JSONValue.Str("x"),
                        "name" to JSONValue.Str("foreign"),
                        "description" to JSONValue.Str("非 glm 源"),
                        "path" to JSONValue.Str("/opt/foreign/SKILL.md"),
                        "scope" to JSONValue.Str("workspace"),
                        "enabled" to JSONValue.Bool(true),
                    ),
                ),
            ),
        )
        val skills = f.store.skills()
        assertEquals(listOf("review"), skills.map { it.name })
        assertTrue(f.transport.calls.any { it == "skills" to "list" })

        f.transport.pluginCatalogReply = testObj(
            "authority" to JSONValue.Str("workspace"),
            "plugins" to JSONValue.Arr(
                listOf(
                    testObj(
                        "pluginId" to JSONValue.Str("seal@official"),
                        "name" to JSONValue.Str("朱批工具"),
                        "marketplace" to JSONValue.Str("official"),
                        "description" to JSONValue.Str("官方插件"),
                        "enabled" to JSONValue.Bool(true),
                        "conflictingPluginIds" to JSONValue.Arr(emptyList()),
                    ),
                    testObj(
                        "pluginId" to JSONValue.Str("conflict@official"),
                        "name" to JSONValue.Str("冲突插件"),
                        "marketplace" to JSONValue.Str("official"),
                        "description" to JSONValue.Str(""),
                        "enabled" to JSONValue.Bool(true),
                        "conflictingPluginIds" to JSONValue.Arr(listOf(JSONValue.Str("seal@official"))),
                    ),
                    testObj(
                        "pluginId" to JSONValue.Str("off@official"),
                        "name" to JSONValue.Str("停用插件"),
                        "marketplace" to JSONValue.Str("official"),
                        "description" to JSONValue.Str(""),
                        "enabled" to JSONValue.Bool(false),
                        "conflictingPluginIds" to JSONValue.Arr(emptyList()),
                    ),
                ),
            ),
        )
        val plugins = f.store.pluginCatalog()
        assertEquals(listOf("seal@official"), plugins.map { it.pluginId })

        // RPC 失败 = 空候选如实（不造假面）
        f.transport.skillsReply = null
        assertEquals(emptyList<SkillInfo>(), f.store.skills())
    }

    // MARK: `#` searchSessions（listTaskList timeline + search 键；补 CommandCenter latent 缺口）

    @Test
    fun searchSessionsUsesSearchKeyAndMapsRows() = runTest {
        val scope = TestScope(StandardTestDispatcher(testScheduler))
        val f = TriggerFixture(scope)
        f.transport.listTaskListReply = testObj(
            "items" to JSONValue.Arr(
                listOf(
                    testObj(
                        "taskId" to JSONValue.Str("sess_abc"),
                        "title" to JSONValue.Str("移动端验证"),
                        "workspacePath" to JSONValue.Str("/conn/ws"),
                        "updatedAt" to testNum(1_700_000_000_000),
                    ),
                ),
            ),
        )
        val hits = f.store.searchSessions("移动端")
        assertEquals(1, hits.size)
        assertEquals("sess_abc", hits[0].id)
        assertEquals("移动端验证", hits[0].title)
        // wire 键名 = search（searchQuery 被服务端忽略——协议文档 §11.1#7）
        val arg = f.transport.lastListTaskListArg
        assertEquals("timeline", arg?.get("kind")?.stringValue)
        assertEquals("移动端", arg?.get("search")?.stringValue)
        // 空 query 不发 RPC
        f.transport.calls.clear()
        assertEquals(emptyList<cn.zhupi.android.protocol.Conversation>(), f.store.searchSessions("  "))
        assertTrue(f.transport.calls.none { it.second == "listTaskList" })
    }
}

/** 触发面测试装置（轻量传输 + 帧面；与 RemoteConversationStoreTest 的 Fixture 分离避免牵连）。 */
internal class TriggerFixture(scope: TestScope) {
    val transport = TriggerTransport()
    val frameSurface = TriggerFrameSurface()
    val workspace = StoreWorkspaceInfo("/conn/ws", workspaceIdentity = "conn-ident")
    val store = RemoteConversationStore(
        transport = transport,
        frameSurface = frameSurface,
        workspace = workspace,
        clientId = "trigger-test-client",
        backgroundDispatcher = StandardTestDispatcher(scope.testScheduler),
    )
}

/** 触发面专用替身传输（Mock 仅测试装配——AGENTS §5-13）。 */
internal class TriggerTransport : RPCChannelTransport {
    val calls = mutableListOf<Pair<String, String>>()

    @Volatile
    var skillsReply: JSONValue? = null

    @Volatile
    var pluginCatalogReply: JSONValue? = null

    @Volatile
    var listTaskListReply: JSONValue? = null

    @Volatile
    var lastListTaskListArg: Map<String, JSONValue>? = null

    override suspend fun call(
        channel: String,
        command: String,
        arg: RPCValue,
        timeout: kotlin.time.Duration,
    ): RPCValue {
        calls.add(channel to command)
        return when (command) {
            "list" -> {
                if (channel != "skills") throw RPCError(message = "fake: unhandled $channel/$command", name = "ErrorObj")
                skillsReply?.let { RPCValue.json(it) }
                    ?: throw RPCError(message = "skills list failed", name = "ErrorObj")
            }
            "getPluginReferenceCatalog" -> {
                pluginCatalogReply?.let { RPCValue.json(it) }
                    ?: throw RPCError(message = "plugin catalog failed", name = "ErrorObj")
            }
            "listTaskList" -> {
                lastListTaskListArg = arg.jsonValue?.objectValue
                listTaskListReply?.let { RPCValue.json(it) } ?: RPCValue.json(testObj())
            }
            else -> throw RPCError(message = "fake: unhandled $command", name = "ErrorObj")
        }
    }

    override suspend fun listen(
        channel: String,
        event: String,
        arg: RPCValue,
        handler: (RPCValue) -> Unit,
        onError: ((RPCError) -> Unit)?,
    ): EventSubscription = EventSubscription { }

    override suspend fun disconnect() {}
}

/** 触发面专用帧面替身（workspace-config handler 登记断言用）。 */
internal class TriggerFrameSurface : ConversationFrameSurface {
    val frameHandlers = LinkedHashMap<String, (V4TopicFrame) -> Unit>()

    override suspend fun ensureConversationFrameStream(workspacePath: String, workspaceIdentity: String?) {}

    override fun setFrameHandler(topic: String, handler: (V4TopicFrame) -> Unit) {
        frameHandlers[topic] = handler
    }

    override fun removeFrameHandler(topic: String) {
        frameHandlers.remove(topic)
    }

    override fun setFrameDropHandler(key: String, handler: () -> Unit) {}
}
