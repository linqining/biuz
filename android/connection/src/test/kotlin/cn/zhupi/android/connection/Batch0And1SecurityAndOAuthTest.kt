package cn.zhupi.android.connection

import cn.zhupi.android.relay.RelayV2
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Batch 0 安全加固回归门（S1 中继禁用 3xx 重定向 + S3 OAuth 回调严格 scheme/host 校验）。
 */
class Batch0And1SecurityAndOAuthTest {

    @Test
    fun relayV2DefaultHttpClientDisablesRedirects() {
        val client = RelayV2.defaultHttpClient()
        assertFalse(client.followRedirects, "禁止 3xx 自动重定向以防 Bearer JWT 外泄")
        assertFalse(client.followSslRedirects, "禁止 HTTPS→HTTP/跨域 3xx 自动重定向")
    }

    @Test
    fun oauthCallbackRequiresExactSchemeHostAndValidPath() {
        val client = ZaiOAuthClient()
        assertTrue(client.isCallbackUrl("https://zcode.z.ai/remote/v4?state=st123&code=cd456"))
        assertTrue(client.isCallbackUrl("https://zcode.z.ai/cn/share/callback?state=st123&code=cd456"))
        assertFalse(
            client.isCallbackUrl("http://zcode.z.ai/remote/v4?state=st123&code=cd456"),
            "禁止 https 回调降级为 http",
        )
        assertFalse(
            client.isCallbackUrl("https://evil.example/cn/share/callback?state=st123&code=cd456"),
            "禁止外部域冒充 OAuth 回调",
        )
        assertFalse(
            client.isCallbackUrl("https://zcode.z.ai/remote/v4"),
            "/remote/v4 缺 state/code 不得误判为回调",
        )
    }

    @Test
    fun workspaceConfigSubscriptionIdAndStreamKey() {
        val nested = cn.zhupi.android.protocol.JSONValue.Obj(
            mapOf(
                "ack" to cn.zhupi.android.protocol.JSONValue.Obj(
                    mapOf("subscriptionId" to cn.zhupi.android.protocol.JSONValue.Str("sub-nested")),
                ),
            ),
        )
        kotlin.test.assertEquals("sub-nested", ZCodeServerConnection.extractSubscriptionId(nested))
        val flat = cn.zhupi.android.protocol.JSONValue.Obj(
            mapOf("subscriptionId" to cn.zhupi.android.protocol.JSONValue.Str("sub-flat")),
        )
        kotlin.test.assertEquals("sub-flat", ZCodeServerConnection.extractSubscriptionId(flat))
        kotlin.test.assertEquals(
            "remote:ssh:h:22:u:/repo",
            ZCodeServerConnection.workspaceStreamKey("/repo", "remote:ssh:h:22:u:/repo"),
        )
        kotlin.test.assertEquals("/repo", ZCodeServerConnection.workspaceStreamKey("/repo", null))
    }

    @Test
    fun discardSharedContextSchemaRequiresStrictContextId() {
        val schema = cn.zhupi.android.protocol.CommandSchemas.payloadSchema("discardSharedContext")!!
        val valid = cn.zhupi.android.protocol.PValidator.validate(
            cn.zhupi.android.protocol.JSONValue.Obj(mapOf("contextId" to cn.zhupi.android.protocol.JSONValue.Str("ctx-1"))),
            schema,
        )
        assertTrue(valid.isValid)
        kotlin.test.assertEquals("ctx-1", valid.value?.get("contextId")?.stringValue)

        val empty = cn.zhupi.android.protocol.PValidator.validate(
            cn.zhupi.android.protocol.JSONValue.Obj(emptyMap()),
            schema,
        )
        assertFalse(empty.isValid, "缺失 contextId 必须拦截")

        val extra = cn.zhupi.android.protocol.PValidator.validate(
            cn.zhupi.android.protocol.JSONValue.Obj(
                mapOf(
                    "contextId" to cn.zhupi.android.protocol.JSONValue.Str("ctx-1"),
                    "extra" to cn.zhupi.android.protocol.JSONValue.Bool(true),
                ),
            ),
            schema,
        )
        assertFalse(extra.isValid, "strict schema 禁止额外键")
    }
}
