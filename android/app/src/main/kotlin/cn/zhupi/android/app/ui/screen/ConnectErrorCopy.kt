package cn.zhupi.android.app.ui.screen

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.common.AppStrings
import cn.zhupi.android.connection.ConnectError
import cn.zhupi.android.connection.ServerConfig

/**
 * 连接层上屏文案的资源映射（UI 走查修复轮 2026-12-20）。`:connection` 是纯 JVM 模块无法
 * 持有资源，其 `ConnectError.headline / friendlyLine / codeLine` 与
 * `ServerConfig.displayName` 的兜底名都是中文常量——英文 locale 下连接失败横幅 / 重连
 * 门页 / 设备页直出中文（模拟器实证：「Desktop connection failed · 无法建立 WebSocket」、
 * 门页「连不上电脑——…」、「我的桌面端」）。UI 一律经本文件取词；`:connection` 的字符串
 * 只留给 JVM 单测与诊断导出。中文词面与 `:connection` 原常量逐字一致（zh 态零变化）。
 */
@StringRes
fun ConnectError.headlineRes(): Int = when (this) {
    is ConnectError.Http -> if (status == 401) R.string.connect_err_headline_http_401 else R.string.connect_err_headline_http
    is ConnectError.Timeout -> R.string.connect_fail_s_timeout_title
    is ConnectError.ProtocolVersion -> R.string.connect_err_headline_protocol
    is ConnectError.EmptyWorkspaces -> R.string.connect_err_headline_empty_workspaces
    is ConnectError.HandshakeFailed -> R.string.connect_err_headline_handshake
    is ConnectError.Transport -> R.string.connect_err_headline_transport
    is ConnectError.RelayAuthRequired -> R.string.cf_relay_auth_required_title
}

/** 人话失败原因（2026-11-26 真机反馈「错误原因要人话」——门页 detail / 横幅 / 设备页同源）。 */
@StringRes
fun ConnectError.friendlyLineRes(): Int = when (this) {
    is ConnectError.Http ->
        if (status == 401) R.string.connect_err_friendly_http_401 else R.string.connect_err_friendly_http
    is ConnectError.Timeout -> R.string.connect_err_friendly_timeout
    is ConnectError.ProtocolVersion -> R.string.connect_err_friendly_protocol
    is ConnectError.EmptyWorkspaces -> R.string.connect_err_friendly_empty_workspaces
    is ConnectError.HandshakeFailed -> R.string.connect_err_friendly_handshake
    is ConnectError.Transport -> R.string.connect_err_friendly_transport
    is ConnectError.RelayAuthRequired -> R.string.connect_err_friendly_relay_auth
}

/**
 * 开发者模式 mono 错误码行：`资源键 to 格式参数`；两种语言逐字相同的行（HTTP/TIMEOUT/
 * HANDSHAKE/WS/workspaces=[]）返回 null，调用方沿用 `codeLine` 原文。
 */
fun ConnectError.codeLineRes(): Pair<Int, Array<Any>>? = when (this) {
    is ConnectError.ProtocolVersion -> R.string.connect_err_code_protocol to arrayOf(actual)
    is ConnectError.RelayAuthRequired -> R.string.connect_err_code_relay_auth to arrayOf()
    else -> null
}

@Composable
fun ConnectError.codeLineText(): String {
    val mapped = codeLineRes()
    return if (mapped == null) codeLine else stringResource(mapped.first, *mapped.second)
}

/** 服务器显示名（未命名桌面回落本地化「我的桌面端」——`ServerConfig.displayName` 是中文常量）。 */
fun ServerConfig.displayTitle(strings: AppStrings): String =
    name ?: relay?.machineName ?: strings.get(R.string.server_default_display_name)

@Composable
fun ServerConfig.displayTitle(): String =
    name ?: relay?.machineName ?: stringResource(R.string.server_default_display_name)
