package cn.zhupi.android.protocol

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [RPCError.isTransportFailure] 分类回归门（2026-12-20 Android 模拟器走查根修）。
 *
 * 根因面：存活探测 `catch (_: Exception)` 一律重连——服务端回执的 fault（方法未实现 /
 * 参数被拒）被当成死连接。判据：客户端本地抛出的超时 / 连接关闭 / 未连接（无 detail）
 * = 传输失败；服务端 fault 恒携 detail 错误对象 = 连接是活的。
 */
class RPCErrorClassificationTest {

    @Test
    fun clientSideTimeoutAndClose_areTransportFailures() {
        assertTrue(RPCError(message = "RPC 超时：zcode-agent.listSessions", name = "TimeoutError").isTransportFailure)
        assertTrue(RPCError(message = "连接已关闭", name = "ConnectionClosed").isTransportFailure)
        assertTrue(RPCError(message = "未连接桌面端", name = "NotConnected").isTransportFailure)
        assertTrue(RPCError(message = "通道未就绪（state=Closed）", name = "NotInitialized").isTransportFailure)
    }

    @Test
    fun serverFault_isNotTransportFailure_evenWhenNamedLikeTimeout() {
        // 替身 methodNotImplemented 回执形态（ChannelClient :535 name="ErrorObj" + detail）
        val notImplemented = JSONValue.Obj(
            mapOf("message" to JSONValue.Str("stub.methodNotImplemented:conversationRowsRangeV4")),
        )
        assertFalse(
            RPCError(message = "RPC 错误对象", name = "ErrorObj", detail = notImplemented).isTransportFailure,
            "服务端 fault 回执 = 连接健在",
        )
        // 桌面侧超时回执名恰为 TimeoutError——回执到了就证明连接没死
        val desktopTimeout = JSONValue.Obj(mapOf("name" to JSONValue.Str("TimeoutError")))
        assertFalse(
            RPCError(message = "桌面超时", name = "TimeoutError", detail = desktopTimeout).isTransportFailure,
            "带 detail 的同名错误不得误判为传输失败",
        )
    }

    @Test
    fun businessNames_withoutDetail_areNotTransportFailures() {
        assertFalse(RPCError(message = "未知 RPC 错误", name = "Error").isTransportFailure)
        assertFalse(RPCError(message = "移动端边界：直写类命令", name = "ReadOnlyViolation").isTransportFailure)
        assertFalse(
            RPCError(message = "fault.connection.handshakeRequired", name = "Error").isTransportFailure,
            "握手闸拒绝是桥重开竞态的自愈面（重握手单点接管），不是死连接",
        )
    }
}
