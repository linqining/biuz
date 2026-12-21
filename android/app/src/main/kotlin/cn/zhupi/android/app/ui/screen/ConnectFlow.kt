package cn.zhupi.android.app.ui.screen

import android.content.Context
import androidx.annotation.StringRes
import cn.zhupi.android.app.R
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.connection.ServerConfig
import cn.zhupi.android.protocol.ConnectURLParser
import java.util.UUID

/**
 * 「识别 → 连接」三路共用动作（剪贴板一键填充 / 扫码识别 / 开发者模式手动表单）：
 * - 中继配对链接（https://…/remote/v4?sid=…&hash=…&mid=…）→ connectRelayLink（装配层按
 *   deviceSid 复用注册表项，重复连接不膨胀列表——AppSession.connectRelayLink 同口径）；
 * - 局域网直连链接 / host:port → ServerConfig 发起连接；同 host:port:useTLS 的已存服务器
 *   就地更新令牌（updateToken 复用注册表项，防重复扫码堆叠条目）。去重面 2026-11-27 起
 *   覆盖**全部**已存服务器（`savedServers`），不再只看最近连接台——多设备场景下
 *   「已配 A，重复扫 B」此前每次都会新建一条 UUID 记录（用户报障同轮根因之三）；
 * - 解析失败 → 返回用户可读错误文案（内联红字，f-err 口径），不发起连接。
 *
 * 错误文案资源化（设置里程碑对账裁决「服务层错误串也进资源」）：本面 UI 自持提示
 * （空输入）经 [context] 取资源（双语）；协议层解析错误（ConnectURLParser.Failure）
 * 是纯枚举，`:protocol` 的 `.error.message` 是中文字面量——英文 locale 内联红字直出
 * 中文（2026-12-20 小屏模拟器实证「Unrecognized address」位直出中文），UI 一律经
 * [ParseError.messageRes] 取资源（zh 词面与 `:protocol` 原常量逐字一致）。
 */

/** 解析错误 → 资源（`:protocol` 是纯 JVM 模块无法持有资源；与 iOS ConnectURLParser 同词面）。 */
@StringRes
internal fun ConnectURLParser.ParseError.messageRes(): Int = when (this) {
    ConnectURLParser.ParseError.missingScheme, ConnectURLParser.ParseError.unrecognizable ->
        R.string.connect_parse_err_unrecognizable
    ConnectURLParser.ParseError.missingPort -> R.string.connect_parse_err_missing_port
}
internal object ConnectFlow {

    /**
     * 识别并连接。返回 null = 连接已发起（mode 转 Connecting）；非 null = 内联错误文案。
     * [manualToken] = 手动表单令牌栏（自动拆解路径 token 缺席时兜底）。
     */
    suspend fun connectFromText(
        context: Context,
        session: AppSession,
        raw: String,
        manualToken: String? = null,
    ): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return context.getString(R.string.connect_empty_input)
        val token = manualToken?.trim()?.takeIf { it.isNotEmpty() }
        return when (val link = ConnectURLParser.extractLink(trimmed)) {
            is ConnectURLParser.ParsedLink.Relay -> {
                session.connectRelayLink(trimmed)
                null
            }
            is ConnectURLParser.ParsedLink.Direct -> {
                connectDirect(session, link.parsed.copy(token = link.parsed.token ?: token))
                null
            }
            null -> when (val parsed = ConnectURLParser.parse(trimmed)) {
                is ConnectURLParser.ParseResult.Success -> {
                    connectDirect(session, parsed.parsed.copy(token = parsed.parsed.token ?: token))
                    null
                }
                is ConnectURLParser.ParseResult.Failure -> context.getString(parsed.error.messageRes())
            }
        }
    }

    private suspend fun connectDirect(session: AppSession, parsed: ConnectURLParser.Parsed) {
        // token 归一为非空串：空串 = --no-token 免鉴权（ServerConfig.token 注）
        val token = parsed.token ?: ""
        // 同 host:port:useTLS 的已存项就地复用（全部已存服务器范围，非仅最近连接台）：
        // 重复扫码/粘贴同一台电脑只更新记录，不新增 UUID 条目
        val saved = session.savedServers.firstOrNull {
            it.relay == null &&
                it.host == parsed.host &&
                it.port == parsed.port &&
                it.useTLS == parsed.useTLS
        }
        if (saved != null) {
            if (token.isNotEmpty() && token != saved.token) {
                session.updateToken(saved, token)
            } else {
                session.connect(saved)
            }
            return
        }
        session.connect(
            ServerConfig(
                id = UUID.randomUUID().toString(),
                name = null,
                host = parsed.host,
                port = parsed.port,
                useTLS = parsed.useTLS,
                token = token,
            ),
        )
    }
}
