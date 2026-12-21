package cn.zhupi.android.store

import cn.zhupi.android.protocol.EventSubscription
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.RPCChannelTransport
import cn.zhupi.android.protocol.RPCError
import cn.zhupi.android.protocol.RPCValue
import cn.zhupi.android.protocol.ToolKind
import cn.zhupi.android.protocol.V4TopicFrame
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

/**
 * Batch 2B（M6–M10）回归门：
 * - M6：adoptCaches 不迁 revision + 标 fullResyncSnapshotsPending；RowRecord 不可变；
 * - M7：RemoteSessionsIndexStore 分片重组器接入（多片快照正确还原，不再静默丢弃）；
 * - M8：row.upserted 忽略窗口外 rowId；loadOlder 过滤 >= oldest 且正常到顶不重试；
 * - M9：workspaceHookReview displayName/displayCommand、node_repl_images base64、
 *       output.display.additions/deletions、state.plan.items、mapToolKind 9 族、
 *       workflowRun.updated 残缺 header no-op + max revision + phaseNames 优先；
 * - M10：setPinned 写失败移除原无键 override；refreshTaskMembership 全败保旧集；
 *        AttachmentUploadService.ensureAllCommitted 等待在途上传完成。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Batch2BSyncAndProjectionTests {

    private class StubTransport(
        private val onCall: suspend (channel: String, command: String, arg: RPCValue) -> RPCValue = { _, _, _ -> RPCValue.Undefined },
    ) : RPCChannelTransport {
        val calls = CopyOnWriteArrayList<Triple<String, String, RPCValue>>()
        var listenHandler: ((RPCValue) -> Unit)? = null

        override suspend fun call(
            channel: String,
            command: String,
            arg: RPCValue,
            timeout: Duration,
        ): RPCValue {
            calls.add(Triple(channel, command, arg))
            return onCall(channel, command, arg)
        }

        override suspend fun listen(
            channel: String,
            event: String,
            arg: RPCValue,
            handler: (RPCValue) -> Unit,
            onError: ((RPCError) -> Unit)?,
        ): EventSubscription {
            listenHandler = handler
            return EventSubscription {}
        }

        override suspend fun disconnect() {}
    }

    @Test
    fun m6AndM8_rowUpsertedOutOfWindowIgnoredAndAdoptCachesMarksFullResync() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = StubTransport { _, command, _ ->
            when (command) {
                "conversationRowsRangeV4" -> RPCValue.json(
                    JSONValue.Obj(
                        mapOf(
                            "atLogEpoch" to JSONValue.Str("ep-1"),
                            "rows" to JSONValue.Arr(
                                listOf(
                                    // 故意含 >= beforeRowId(10) 的非法行，验证游标守卫丢弃它
                                    JSONValue.Obj(mapOf("rowId" to JSONValue.Int(10), "kind" to JSONValue.Str("assistantText"), "text" to JSONValue.Str("dup"))),
                                    JSONValue.Obj(mapOf("rowId" to JSONValue.Int(12), "kind" to JSONValue.Str("assistantText"), "text" to JSONValue.Str("newer"))),
                                ),
                            ),
                            "hasMore" to JSONValue.Bool(false),
                        ),
                    ),
                )
                else -> RPCValue.Undefined
            }
        }
        val oldStore = RemoteConversationStore(
            transport = transport,
            frameSurface = FakeConversationFrameSurface(CopyOnWriteArrayList()),
            workspace = StoreWorkspaceInfo("/ws"),
            clientId = "c-1",
            backgroundDispatcher = dispatcher,
        )
        val snap = V4TopicFrame(
            topic = "conversation/s1",
            subscriptionId = "sub-1",
            fromSeq = 0,
            toSeq = 1,
            sentAt = null,
            snapshot = JSONValue.Obj(
                mapOf(
                    "logEpoch" to JSONValue.Str("ep-1"),
                    "revision" to JSONValue.Int(7),
                    "rows" to JSONValue.Obj(
                        mapOf(
                            "window" to JSONValue.Arr(
                                listOf(
                                    JSONValue.Obj(mapOf("rowId" to JSONValue.Int(10), "kind" to JSONValue.Str("assistantText"), "text" to JSONValue.Str("hi"))),
                                ),
                            ),
                            "firstRowId" to JSONValue.Int(1),
                            "totalCount" to JSONValue.Int(10),
                        ),
                    ),
                ),
            ),
            deltas = emptyList(),
        )
        oldStore.handleConversationFrameLocked("s1", snap)

        // M8：窗口外 row.upserted 必须 no-op
        oldStore.handleConversationFrameLocked(
            "s1",
            V4TopicFrame(
                topic = "conversation/s1",
                subscriptionId = "sub-1",
                fromSeq = 1,
                toSeq = 2,
                sentAt = null,
                snapshot = null,
                deltas = listOf(
                    JSONValue.Obj(
                        mapOf(
                            "op" to JSONValue.Str("row.upserted"),
                            "row" to JSONValue.Obj(mapOf("rowId" to JSONValue.Int(3), "kind" to JSONValue.Str("assistantText"), "text" to JSONValue.Str("ghost"))),
                        ),
                    ),
                ),
            ),
        )
        assertNull(oldStore.rows["s1"]?.get(3), "row.upserted 对未加载行必须 no-op")
        assertEquals(1, oldStore.rows["s1"]?.size)

        // M8：loadOlder 过滤 rowId >= oldest(10) 且正常到顶只打 1 次 RPC（不再退避重试）
        val hasMore = oldStore.loadOlder("s1")
        assertFalse(hasMore)
        assertEquals(1, transport.calls.count { it.second == "conversationRowsRangeV4" }, "正常到顶不应退避重试")
        assertNull(oldStore.rows["s1"]?.get(12), "游标守卫应丢弃 >= oldest 的行")

        // M6：adoptCaches 不迁 stateRevisions，且标 fullResyncSnapshotsPending
        val exported = oldStore.exportCaches()
        val newStore = RemoteConversationStore(
            transport = transport,
            frameSurface = FakeConversationFrameSurface(CopyOnWriteArrayList()),
            workspace = StoreWorkspaceInfo("/ws"),
            clientId = "c-1",
            backgroundDispatcher = dispatcher,
        )
        newStore.adoptCaches(exported)
        assertNull(newStore.conversationStateRevisions["s1"])
        assertTrue("s1" in newStore.fullResyncSnapshotsPending)
        oldStore.dispose()
        newStore.dispose()
    }

    @Test
    fun m7_sessionsIndexReassemblesMultiFragmentSnapshot() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val transport = StubTransport { _, command, _ ->
            if (command == "subscribeSessionsIndexV4") {
                RPCValue.json(
                    JSONValue.Obj(
                        mapOf("ack" to JSONValue.Obj(mapOf("subscriptionId" to JSONValue.Str("sub-idx-1")))),
                    ),
                )
            } else {
                RPCValue.Undefined
            }
        }
        val indexStore = RemoteSessionsIndexStore(
            transport = transport,
            workspace = StoreWorkspaceInfo("/ws"),
            backgroundDispatcher = dispatcher,
        )
        indexStore.ensureSubscribed()
        val logicalJson = """
            {
              "topic": "sessions-index//ws",
              "subscriptionId": "sub-idx-1",
              "fromSeq": 0,
              "toSeq": 1,
              "payload": {
                "kind": "snapshot",
                "snapshot": {
                  "logEpoch": "ep-idx",
                  "sessions": [
                    {"sessionId": "sess-frag", "title": "分片还原会话", "phase": "idle"}
                  ]
                }
              }
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val mid = logicalJson.size / 2
        val part0 = Base64.getEncoder().encodeToString(logicalJson.copyOfRange(0, mid))
        val part1 = Base64.getEncoder().encodeToString(logicalJson.copyOfRange(mid, logicalJson.size))

        fun fragment(idx: Int, b64: String): RPCValue = RPCValue.json(
            JSONValue.Obj(
                mapOf(
                    "wireVersion" to JSONValue.Int(1),
                    "kind" to JSONValue.Str("fragment"),
                    "deliveryKind" to JSONValue.Str("snapshot"),
                    "logicalFrameId" to JSONValue.Str("lf-1"),
                    "logicalFrameOrdinal" to JSONValue.Int(1),
                    "topic" to JSONValue.Str("sessions-index//ws"),
                    "subscriptionId" to JSONValue.Str("sub-idx-1"),
                    "fragmentIndex" to JSONValue.Int(idx),
                    "fragmentCount" to JSONValue.Int(2),
                    "logicalBytes" to JSONValue.Int(logicalJson.size),
                    "dataBase64" to JSONValue.Str(b64),
                ),
            ),
        )
        transport.listenHandler?.invoke(fragment(0, part0))
        transport.listenHandler?.invoke(fragment(1, part1))
        advanceUntilIdle()
        val list = indexStore.currentConversations()
        assertEquals(1, list.size, "多片 sessions-index 快照应重组成功而非静默丢弃")
        assertEquals("分片还原会话", list.single().title)
        indexStore.dispose()
    }

    @Test
    fun m9AndM10_projectionsRollbackAndInFlightAttachmentCommit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var failAllMembership = false
        val transport = StubTransport { channel, command, _ ->
            when {
                channel == "zcode-task" && command == "setTaskPinned" ->
                    throw RPCError("pin denied", name = "Denied")
                channel == "zcode-task" && (command == "listPinnedTasks" || command == "listArchivedTasks") -> {
                    if (failAllMembership) throw RPCError("offline", name = "TransportError")
                    RPCValue.json(
                        JSONValue.Obj(
                            mapOf("items" to JSONValue.Arr(listOf(JSONValue.Obj(mapOf("taskId" to JSONValue.Str("s-keep")))))),
                        ),
                    )
                }
                else -> RPCValue.Undefined
            }
        }
        val index = RemoteSessionsIndexStore(transport, StoreWorkspaceInfo("/ws"), dispatcher)
        val store = RemoteConversationStore(
            transport = transport,
            frameSurface = FakeConversationFrameSurface(CopyOnWriteArrayList()),
            workspace = StoreWorkspaceInfo("/ws"),
            sessionsIndex = index,
            clientId = "c-1",
            backgroundDispatcher = dispatcher,
        )

        // M9：workspaceHookReview / state.plan.items / mapToolKind / node_repl_images / workflowRun
        val hookItems = store.parseHookReviewItemsImpl(
            payload = mapOf(
                "items" to JSONValue.Arr(
                    listOf(
                        JSONValue.Obj(
                            mapOf(
                                "reviewItemId" to JSONValue.Str("hk-1"),
                                "displayName" to JSONValue.Str("Format Check"),
                                "displayCommand" to JSONValue.Str("ktlint --check"),
                                "trustState" to JSONValue.Str("pending"),
                            ),
                        ),
                    ),
                ),
            ),
            dict = emptyMap(),
        )
        assertEquals("Format Check", hookItems.single().title)
        assertEquals("ktlint --check", hookItems.single().detail)

        val planTodos = store.parseStateTodos(
            JSONValue.Obj(
                mapOf(
                    "plan" to JSONValue.Obj(
                        mapOf(
                            "items" to JSONValue.Arr(
                                listOf(
                                    JSONValue.Obj(mapOf("id" to JSONValue.Str("1"), "content" to JSONValue.Str("修 M9"), "status" to JSONValue.Str("inProgress"))),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(1, planTodos?.size)
        assertEquals("修 M9", planTodos?.single()?.title)

        assertEquals(ToolKind.todo, store.mapToolKind("TodoWrite"))
        assertEquals(ToolKind.mcp, store.mapToolKind("mcp__github__search"))
        assertEquals(ToolKind.webfetch, store.mapToolKind("WebFetch"))
        assertEquals(ToolKind.search, store.mapToolKind("WebSearch"))

        val toolMsg = store.toolCallRowMessageImpl(
            row = mapOf(
                "rowId" to JSONValue.Int(1),
                "kind" to JSONValue.Str("toolCall"),
                "toolName" to JSONValue.Str("Edit"),
                "status" to JSONValue.Str("success"),
                "output" to JSONValue.Obj(
                    mapOf(
                        "text" to JSONValue.Str("done"),
                        "display" to JSONValue.Obj(
                            mapOf(
                                "kind" to JSONValue.Str("file_diff"),
                                "additions" to JSONValue.Int(5),
                                "deletions" to JSONValue.Int(3),
                                "images" to JSONValue.Arr(
                                    listOf(
                                        JSONValue.Obj(mapOf("mimeType" to JSONValue.Str("image/png"), "base64" to JSONValue.Str("iVBORw0KGgo="))),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
            rowId = 1,
            id = "row-1",
            includeRetryCursor = false,
        )
        assertEquals(5, toolMsg.toolCall?.addedLines)
        assertEquals(3, toolMsg.toolCall?.removedLines)
        assertEquals("iVBORw0KGgo=", toolMsg.toolCall?.images?.single()?.base64)

        store.applyWorkflowRunUpdatedLocked(
            "s1",
            mapOf(
                "runId" to JSONValue.Str("ghost-1"),
                "revision" to JSONValue.Int(3),
                "run" to JSONValue.Obj(mapOf("status" to JSONValue.Str("running"))),
            ),
        )
        assertNull(store.workflowRunTables["s1"], "残缺 header 不得新建幽灵 run")

        val parsedRun = RemoteConversationStore.parseWorkflowRun(
            JSONValue.Obj(
                mapOf(
                    "runId" to JSONValue.Str("run-1"),
                    "status" to JSONValue.Str("running"),
                    "phaseNames" to JSONValue.Arr(listOf(JSONValue.Str("Plan"), JSONValue.Str("Code"), JSONValue.Str("Test"))),
                    "phases" to JSONValue.Arr(listOf(JSONValue.Obj(mapOf("name" to JSONValue.Str("Plan"), "rounds" to JSONValue.Int(1))))),
                    "currentPhase" to JSONValue.Str("Plan"),
                    "nodes" to JSONValue.Arr(emptyList()),
                ),
            ),
        )
        assertEquals(listOf("Plan", "Code", "Test"), parsedRun?.nodes?.map { it.label })
        assertEquals(3, parsedRun?.phaseCount)

        // M10：setPinned 失败回滚时移除原不存在的 override 键（不得写 false 永久遮蔽）
        index.pinnedTaskIds = setOf("s-keep")
        store.setPinned(false, "s-keep")
        assertFalse(index.pinnedOverrides.containsKey("s-keep"), "失败回滚应移除原不存在的 override 键")

        // M10：refreshTaskMembership 全区失败保留上次成功集合
        failAllMembership = true
        store.refreshTaskMembership()
        assertTrue("s-keep" in index.pinnedTaskIds, "全区失败不得清空上次成功的 pinnedTaskIds")

        // M10：AttachmentUploadService.ensureAllCommitted 等待在途上传完成而非提前返 false
        val beginGate = CompletableDeferred<Unit>()
        val fakeStore = object : ConversationStore by EmptyConversationStore() {
            override suspend fun attachmentBeginV4(
                sessionId: String,
                uploadId: String,
                fileName: String,
                mime: String,
                totalBytes: Int,
                totalChunks: Int,
                checksum: String,
            ): Result<AttachmentBeginOutcome> {
                beginGate.await()
                return Result.success(AttachmentBeginOutcome.Committed(ref = "zcode-artifact://s1/ok"))
            }
        }
        val uploadSvc = AttachmentUploadService(fakeStore, "s1", dispatcher)
        assertTrue(uploadSvc.add("a.txt", "text/plain", "hello".toByteArray()))
        val bgUpload = launch { uploadSvc.ensureAllCommitted() }
        advanceUntilIdle()
        var committedResult: Boolean? = null
        val waiter = launch { committedResult = uploadSvc.ensureAllCommitted() }
        advanceUntilIdle()
        assertNull(committedResult, "第二个 ensureAllCommitted 应挂起等待在途上传而非立即返回 false")
        beginGate.complete(Unit)
        advanceUntilIdle()
        bgUpload.join()
        waiter.join()
        assertEquals(true, committedResult, "在途上传成功后等待方应拿到 true")

        store.dispose()
        index.dispose()
    }
}
