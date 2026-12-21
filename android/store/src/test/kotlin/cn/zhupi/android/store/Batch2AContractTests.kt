package cn.zhupi.android.store

import cn.zhupi.android.protocol.EventSubscription
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.RPCChannelTransport
import cn.zhupi.android.protocol.RPCError
import cn.zhupi.android.protocol.RPCValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest

/**
 * Batch 2A 协议契约回归门（P13）：
 * - setting.update 返回 RPCValue.Undefined 不得误判失败并跌落 settingService；
 * - file.readBinaryPreview 发 {path, maxBytes} 而非 {offset, length}；
 * - RemoteTaskStore.groupedTaskViewStructure 走 task-groups.read 并解析 workspaceKey/order。
 */
class Batch2AContractTests {

    private class RecordingTransport(
        private val responder: (channel: String, command: String, arg: RPCValue) -> RPCValue,
    ) : RPCChannelTransport {
        val calls = mutableListOf<Triple<String, String, RPCValue>>()

        override suspend fun call(
            channel: String,
            command: String,
            arg: RPCValue,
            timeout: Duration,
        ): RPCValue {
            calls.add(Triple(channel, command, arg))
            return responder(channel, command, arg)
        }

        override suspend fun listen(
            channel: String,
            event: String,
            arg: RPCValue,
            handler: (RPCValue) -> Unit,
            onError: ((RPCError) -> Unit)?,
        ): EventSubscription = EventSubscription {}

        override suspend fun disconnect() {}
    }

    @Test
    fun settingUpdateAcceptsUndefinedVoidReplyWithoutFallingThrough() = runTest {
        val transport = RecordingTransport { channel, command, _ ->
            if (channel == "setting" && command == "update") {
                RPCValue.Undefined
            } else {
                error("unexpected call $channel.$command")
            }
        }
        val store = RemoteConversationStore(
            transport = transport,
            frameSurface = FakeConversationFrameSurface(java.util.concurrent.CopyOnWriteArrayList()),
            workspace = StoreWorkspaceInfo("/ws"),
            clientId = "test-client",
            backgroundDispatcher = StandardTestDispatcher(testScheduler),
        )
        val err = store.setBehaviorSetting("messageStreamShowTodos", JSONValue.Bool(true))
        assertNull(err, "setting.update 返回 Undefined 属正常 Promise<void>，不得报错")
        assertEquals(1, transport.calls.size, "不得跌落调用不存在的 settingService")
        assertEquals("setting", transport.calls.single().first)
    }

    @Test
    fun readBinaryPreviewSendsMaxBytesInsteadOfOffsetLength() = runTest {
        val transport = RecordingTransport { _, _, _ ->
            RPCValue.json(
                JSONValue.Obj(
                    mapOf("dataBase64" to JSONValue.Str(java.util.Base64.getEncoder().encodeToString("abc".toByteArray()))),
                ),
            )
        }
        val fileStore = RemoteFileStore(
            transport = transport,
            workspace = StoreWorkspaceInfo("/ws"),
            backgroundDispatcher = StandardTestDispatcher(testScheduler),
        )
        val bytes = fileStore.binaryPreview("/ws/a.png", maxBytes = 1_048_576)
        assertNotNull(bytes)
        assertEquals("abc", bytes.decodeToString())
        val argObj = transport.calls.single().third.jsonValue?.objectValue!!
        assertEquals("/ws/a.png", argObj["path"]?.stringValue)
        assertEquals(1_048_576, argObj["maxBytes"]?.intValue)
        assertFalse(argObj.containsKey("offset"))
        assertFalse(argObj.containsKey("length"))
    }

    @Test
    fun groupedTaskViewStructureCallsTaskGroupsReadAndParsesUpstreamShape() = runTest {
        val transport = RecordingTransport { channel, command, _ ->
            assertEquals("task-groups", channel)
            assertEquals("read", command)
            RPCValue.json(
                JSONValue.Obj(
                    mapOf(
                        "groups" to JSONValue.Arr(
                            listOf(
                                JSONValue.Obj(mapOf("id" to JSONValue.Str("g2"), "title" to JSONValue.Str("二组"))),
                                JSONValue.Obj(mapOf("id" to JSONValue.Str("g1"), "title" to JSONValue.Str("一组"))),
                            ),
                        ),
                        "members" to JSONValue.Arr(
                            listOf(
                                JSONValue.Obj(
                                    mapOf(
                                        "groupId" to JSONValue.Str("g1"),
                                        "workspaceKey" to JSONValue.Str("remote:ssh:h:22:u:/repo"),
                                        "taskId" to JSONValue.Str("t-1"),
                                        "sortOrder" to JSONValue.Int(1),
                                    ),
                                ),
                            ),
                        ),
                        "order" to JSONValue.Arr(
                            listOf(
                                JSONValue.Obj(
                                    mapOf(
                                        "type" to JSONValue.Str("group"),
                                        "key" to JSONValue.Str("g1"),
                                        "sortOrder" to JSONValue.Int(0),
                                    ),
                                ),
                                JSONValue.Obj(
                                    mapOf(
                                        "type" to JSONValue.Str("group"),
                                        "key" to JSONValue.Str("g2"),
                                        "sortOrder" to JSONValue.Int(1),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            )
        }
        val taskStore = RemoteTaskStore(
            transport = transport,
            workspace = StoreWorkspaceInfo("/ws"),
            conversationStore = null,
            backgroundDispatcher = StandardTestDispatcher(testScheduler),
        )
        val grouping = taskStore.groupedTaskViewStructure()
        assertNotNull(grouping)
        assertEquals(listOf("g1", "g2"), grouping.groups.map { it.id }, "应按 order[].sortOrder 排序")
        assertEquals(listOf("t-1"), grouping.groups[0].taskIds)
        assertTrue(grouping.groups[0].taskRefs.single().workspacePath == "remote:ssh:h:22:u:/repo")
    }
}
