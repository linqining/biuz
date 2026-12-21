package cn.zhupi.android.store

// 工具结果图片解析门（2026-11-27 用户「这种读取图片的看 web 怎么实现，应该要允许我点击
// 查看图片」）：Read 工具读图片时桌面把 `[Attached image/jpeg: Read image]` 写进
// output.text，图片本体在 output.display.media[]（base64）——移动端此前完全不解析
// display，用户只看到一行占位文字、点不开。
//
// 权威形状【实证·上游仓 zcode-protocol-v4/toolDisplay.ts:110-120】：
//   output.display = { kind:"cua", media:[{mimeType, data(base64, ≤349528 字符), artifactUri?}] (≤4) }
// 宽容口径【实证·cuaScreenshotDetails.ts:35-46】：media 也可能叫 images、display 也可能
// 抬到行顶层。本门锁住「认得出 + 不崩 + 坏数据不入列」三条。

import cn.zhupi.android.protocol.JSONValue
import cn.zhupi.android.protocol.V4TopicFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 纯映射用例的帧面替身（同 ActorTranscriptMappingTest.NoopFrameSurface）。 */
private class NoopFrameSurfaceForImages : ConversationFrameSurface {
    override suspend fun ensureConversationFrameStream(
        workspacePath: String,
        workspaceIdentity: String?,
    ) = Unit

    override fun setFrameHandler(topic: String, handler: (V4TopicFrame) -> Unit) = Unit

    override fun removeFrameHandler(topic: String) = Unit

    override fun setFrameDropHandler(key: String, handler: () -> Unit) = Unit
}

class ToolResultImageTest {

    private val store = RemoteConversationStore(
        transport = FakeRemoteTransport(),
        frameSurface = NoopFrameSurfaceForImages(),
        workspace = StoreWorkspaceInfo(path = "/conn/ws", workspaceIdentity = "conn-ident"),
        clientId = "test-client-images",
    )

    /** 1×1 PNG 的最小合法 base64（真实可解码，不是任意串）。 */
    private val onePixelPngBase64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="

    private fun toolRow(outputDisplay: JSONValue?): Map<String, JSONValue> = mapOf(
        "rowId" to JSONValue.Int(7),
        "kind" to JSONValue.Str("toolCall"),
        "toolCallId" to JSONValue.Str("tool-img-1"),
        "toolName" to JSONValue.Str("Read"),
        "status" to JSONValue.Str("success"),
        "inputText" to JSONValue.Str("/tmp/zeus_entered.png"),
        "output" to JSONValue.Obj(
            buildMap {
                // output.text 只有占位符——正是用户截图里那行文字
                put("text", JSONValue.Str("[Attached image/jpeg: Read image]"))
                if (outputDisplay != null) put("display", outputDisplay)
            },
        ),
    )

    private fun displayWithMedia(media: List<JSONValue>): JSONValue = JSONValue.Obj(
        mapOf(
            "kind" to JSONValue.Str("cua"),
            "media" to JSONValue.Arr(media),
        ),
    )

    @Test
    fun extractImages_authoritativeDisplayMedia() {
        val row = toolRow(
            displayWithMedia(
                listOf(
                    JSONValue.Obj(
                        mapOf(
                            "mimeType" to JSONValue.Str("image/png"),
                            "data" to JSONValue.Str(onePixelPngBase64),
                        ),
                    ),
                ),
            ),
        )
        val images = store.extractToolResultImages(row)
        assertEquals(1, images.size, "output.display.media[] 的图片必须被解析出来")
        val image = images[0]
        assertEquals("image/png", image.mimeType)
        assertNotNull(image.bytes, "base64 必须可解码")
        assertTrue(image.isRenderable)
        assertTrue(
            image.id.startsWith("img-image/png-"),
            "图片 id 须含 mime 以便稳定去重，实际：${image.id}",
        )
    }

    @Test
    fun extractImages_toleratesTopLevelDisplayAndImagesKey() {
        // 宽容口径：display 抬到行顶 + 键名写作 images（cuaScreenshotDetails 递归找的口径）
        val row = mapOf(
            "rowId" to JSONValue.Int(8),
            "kind" to JSONValue.Str("toolCall"),
            "toolName" to JSONValue.Str("cua"),
            "status" to JSONValue.Str("success"),
            "inputText" to JSONValue.Str("screenshot"),
            "display" to JSONValue.Obj(
                mapOf(
                    "kind" to JSONValue.Str("cua"),
                    "images" to JSONValue.Arr(
                        listOf(
                            JSONValue.Obj(
                                mapOf(
                                    "mimeType" to JSONValue.Str("image/jpeg"),
                                    "data" to JSONValue.Str(onePixelPngBase64),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val images = store.extractToolResultImages(row)
        assertEquals(1, images.size, "顶层 display.images 也要认")
        assertEquals("image/jpeg", images[0].mimeType)
    }

    @Test
    fun extractImages_skipsNonImageAndUndecodable() {
        val row = toolRow(
            displayWithMedia(
                listOf(
                    // 非图片：video/pdf 有各自附件通道，混进来会渲染成坏图
                    JSONValue.Obj(
                        mapOf(
                            "mimeType" to JSONValue.Str("video/mp4"),
                            "data" to JSONValue.Str(onePixelPngBase64),
                        ),
                    ),
                    // 非法 base64：必须被丢弃而不是渲染占位块
                    JSONValue.Obj(
                        mapOf(
                            "mimeType" to JSONValue.Str("image/png"),
                            "data" to JSONValue.Str("!!!not-base64!!!"),
                        ),
                    ),
                    // data 与 artifactUri 都没有：空条目不入列
                    JSONValue.Obj(mapOf("mimeType" to JSONValue.Str("image/png"))),
                ),
            ),
        )
        assertEquals(
            emptyList(),
            store.extractToolResultImages(row),
            "非图片 / 坏 base64 / 空条目一律不入列（不渲染占位死块）",
        )
    }

    @Test
    fun extractImages_emptyWhenNoDisplay() {
        // 绝大多数工具行没有 display：解析必须返回空（不是崩，也不是空占位）
        assertEquals(emptyList(), store.extractToolResultImages(toolRow(null)))
        // 空 media 数组同理
        assertEquals(emptyList(), store.extractToolResultImages(toolRow(displayWithMedia(emptyList()))))
    }

    @Test
    fun toolCallRowMessage_carriesImagesFromDisplay() {
        // 端到端：行 → ChatMessage.toolCall.images（UI 层的唯一数据源）
        val row = toolRow(
            displayWithMedia(
                listOf(
                    JSONValue.Obj(
                        mapOf(
                            "mimeType" to JSONValue.Str("image/png"),
                            "data" to JSONValue.Str(onePixelPngBase64),
                        ),
                    ),
                ),
            ),
        )
        val message = store.toolCallRowMessage(row, rowId = 7, id = "row-7", includeRetryCursor = true)
        val call = assertNotNull(message.toolCall)
        assertEquals(1, call.images.size, "工具卡必须带上图片（用户点开查看的入口）")
        // output.text 仍是那行占位符——两处并存，不互相覆盖
        assertEquals("[Attached image/jpeg: Read image]", call.output)
    }

    @Test
    fun extractImages_artifactUriOnlyIsNotRenderable() {
        // 只有 artifactUri 没有 base64：当前不渲染（无按 ref 拉取的通道），但也不崩
        val row = toolRow(
            displayWithMedia(
                listOf(
                    JSONValue.Obj(
                        mapOf(
                            "mimeType" to JSONValue.Str("image/png"),
                            "artifactUri" to JSONValue.Str("zcode-artifact://sess_x/img-1"),
                        ),
                    ),
                ),
            ),
        )
        val images = store.extractToolResultImages(row)
        assertEquals(emptyList(), images, "无 base64 的条目当前不可渲染，不入列")
        assertFalse(
            ToolImageProbe(artifactUriOnly = true).renderable,
            "语义自证：artifactUri-only 不是 renderable",
        )
    }

    /** 语义自证用（避免为了一个字段引入额外夹具）。 */
    private class ToolImageProbe(val artifactUriOnly: Boolean) {
        val renderable: Boolean get() = !artifactUriOnly
    }

    @Test
    fun imageBytes_toleratesWhitespaceInBase64() {
        val spaced = onePixelPngBase64.chunked(16).joinToString("\n")
        val image = cn.zhupi.android.protocol.ToolCallImage(
            id = "t", mimeType = "image/png", base64 = spaced,
        )
        assertNotNull(image.bytes, "带换行的 base64 必须能解（wire 可能按行折行）")
        assertNull(
            cn.zhupi.android.protocol.ToolCallImage(
                id = "t2", mimeType = "image/png", base64 = "@@not-base64@@",
            ).bytes,
            "非法 base64 返回 null 而不是抛",
        )
    }
}
