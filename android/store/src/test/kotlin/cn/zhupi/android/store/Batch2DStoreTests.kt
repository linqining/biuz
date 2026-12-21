package cn.zhupi.android.store

import cn.zhupi.android.protocol.EventSubscription
import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.RPCChannelTransport
import cn.zhupi.android.protocol.RPCError
import cn.zhupi.android.protocol.RPCValue
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Batch2DStoreTests {

    private class CountingTransport(
        private val responder: (channel: String, command: String, arg: JSONValue?) -> JSONValue,
    ) : RPCChannelTransport {
        val calls = ArrayList<Pair<String, String>>()

        override suspend fun call(
            channel: String,
            command: String,
            arg: RPCValue,
            timeout: kotlin.time.Duration,
        ): RPCValue {
            calls.add(channel to command)
            return RPCValue.json(responder(channel, command, arg.jsonValue))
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

    @Test
    fun hasMoreChanges_usesCachedCountWithoutExtraRpc_andNeverCallsGetChangesForBranch() = runBlocking {
        val twentyOneChanges = (1..21).map { idx ->
            JSONValue.Obj(
                mapOf(
                    "path" to JSONValue.Str("src/File$idx.kt"),
                    "added" to JSONValue.Int(1),
                    "removed" to JSONValue.Int(0),
                ),
            )
        }
        val transport = CountingTransport { channel, command, _ ->
            when {
                channel == "git" && command == "getChanges" -> JSONValue.Arr(twentyOneChanges)
                channel == "git" && command == "getBranchComparison" -> JSONValue.Obj(
                    mapOf(
                        "baseRef" to JSONValue.Str("main"),
                        "headRef" to JSONValue.Str("feat"),
                        "changes" to JSONValue.Arr(twentyOneChanges.take(5)),
                    ),
                )
                channel == "git" && command == "getDiff" -> JSONValue.Obj(mapOf("patch" to JSONValue.Str("")))
                else -> JSONValue.Obj(emptyMap())
            }
        }
        val store = RemoteFileStore(transport, StoreWorkspaceInfo("/tmp/ws"))

        val unstaged = store.diffFiles(sourceId = "unstaged")
        assertEquals(20, unstaged.size)
        val callsAfterFetch = transport.calls.count { it == ("git" to "getChanges") }
        assertEquals(1, callsAfterFetch)

        // hasMoreChanges 必须读缓存，不发二次 RPC
        assertTrue(store.hasMoreChanges("unstaged"))
        assertEquals(1, transport.calls.count { it == ("git" to "getChanges") })

        // branch 源同样走缓存且永不发 git.getChanges(sourceId="branch")
        val branch = store.diffFiles(sourceId = "branch")
        assertEquals(5, branch.size)
        assertFalse(store.hasMoreChanges("branch"))
        assertEquals(1, transport.calls.count { it == ("git" to "getChanges") })
    }

    @Test
    fun sessionContextUsage_retainsAutoCompactThresholdAndCumulative() = runBlocking {
        val transport = CountingTransport { _, _, _ -> JSONValue.Obj(emptyMap()) }
        val store = RemoteConversationStore(
            transport = transport,
            frameSurface = object : ConversationFrameSurface {
                override suspend fun ensureConversationFrameStream(workspacePath: String, workspaceIdentity: String?) {}
                override fun setFrameHandler(topic: String, handler: (cn.zhupi.android.protocol.V4TopicFrame) -> Unit) {}
                override fun removeFrameHandler(topic: String) {}
                override fun setFrameDropHandler(key: String, handler: () -> Unit) {}
            },
            workspace = StoreWorkspaceInfo("/tmp/ws"),
            sessionsIndex = null,
            clientId = "client-2d",
        )
        store.snapshotState["sess-usage"] = JSONValue.Obj(
            mapOf(
                "usage" to JSONValue.Obj(
                    mapOf(
                        "contextWindow" to JSONValue.Obj(
                            mapOf(
                                "usedTokens" to JSONValue.Int(64_000),
                                "maxTokens" to JSONValue.Int(200_000),
                                "autoCompactThresholdTokens" to JSONValue.Int(160_000),
                            ),
                        ),
                        "cumulative" to JSONValue.Obj(
                            mapOf(
                                "inputTokens" to JSONValue.Int(120_000),
                                "outputTokens" to JSONValue.Int(15_000),
                                "cacheReadTokens" to JSONValue.Double(3_000_000_000.0),
                                "cacheWriteTokens" to JSONValue.Int(4_000),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val usage = store.sessionContextUsage("sess-usage")
        assertNotNull(usage)
        assertEquals(64_000, usage.used)
        assertEquals(200_000, usage.size)
        assertEquals(160_000, usage.autoCompactThresholdTokens)
        assertNotNull(usage.cumulative)
        assertEquals(120_000L, usage.cumulative!!.inputTokens)
        assertEquals(15_000L, usage.cumulative!!.outputTokens)
        assertEquals(3_000_000_000L, usage.cumulative!!.cacheReadTokens)
        assertEquals(4_000L, usage.cumulative!!.cacheWriteTokens)
        assertEquals(3_000_139_000L, usage.cumulative!!.totalTokens)
    }
}
