package cn.zhupi.android.app.ui.screen

import androidx.annotation.StringRes
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.common.AppStrings
import cn.zhupi.android.app.ui.common.AppStringsHolder

/**
 * P-017 连接失败 14 种文案（web `webRemoteControlScreenCopy.ts:16-141` zh-CN 全量
 * 直译；miniprogram `connection-screen-model.js` FAILURE 同源镜像）。
 *
 * 文案单一真相源 = `strings_walk_nonui.xml` / `values-en`（UI 走查修复轮 2026-12-20
 * 收口：原 Kotlin 内嵌 zh 字面量表在英文 locale 直出中文）。词条按 reason 前缀
 * `cf_<slug>_*` 落资源；动作标签复用既有键（connect_reconnect / chat_load_retry /
 * state_action_retry / gate_rescan / login_entry）。
 *
 * ConnectError 类型映射：
 * - Http 401 → invalid-mobile-connection（校验失败）
 * - Timeout → desktop-bootstrap-timeout（响应超时）
 * - ProtocolVersion → unexpected-error（未知异常——协议不匹配属非预期）
 * - EmptyWorkspaces → workspace-closed（工作区关闭）
 * - HandshakeFailed → unexpected-error（未知异常）
 * - Transport → relay-unavailable（中转异常）
 * - 兜底 → unexpected-error
 */
data class ConnectFailureCopy(
    val reason: String,
    val tone: String,
    val badge: String,
    val title: String,
    val description: String,
    val detailLabel: String,
    val nextSteps: List<String>,
    val action: String,
)

/** [ConnectFailureCopy] 的资源 id 底稿（tone / reason 是机读词表 token，非用户可见文案）。 */
private data class ConnectFailureCopyIds(
    val tone: String,
    @StringRes val badge: Int,
    @StringRes val title: Int,
    @StringRes val description: Int,
    @StringRes val detailLabel: Int,
    val nextSteps: List<Int>,
    @StringRes val action: Int,
)

private val FAILURE_COPY = mapOf(
    "device-not-owned" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_device_not_owned_badge,
        R.string.cf_device_not_owned_title,
        R.string.cf_device_not_owned_desc,
        R.string.cf_detail_reason,
        listOf(R.string.cf_device_not_owned_step1, R.string.cf_device_not_owned_step2),
        R.string.connect_reconnect,
    ),
    "session-not-found" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_session_not_found_badge,
        R.string.cf_session_not_found_title,
        R.string.cf_session_not_found_desc,
        R.string.cf_detail_relay,
        listOf(R.string.cf_session_not_found_step1, R.string.cf_session_not_found_step2),
        R.string.chat_load_retry,
    ),
    "session-expired" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_session_expired_badge,
        R.string.cf_session_expired_title,
        R.string.cf_session_expired_desc,
        R.string.cf_detail_ended,
        listOf(R.string.cf_session_expired_step1, R.string.cf_session_expired_step2),
        R.string.chat_load_retry,
    ),
    "session-conflict" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_session_conflict_badge,
        R.string.cf_session_conflict_title,
        R.string.cf_session_conflict_desc,
        R.string.cf_detail_relay,
        listOf(R.string.cf_session_conflict_step1, R.string.cf_session_conflict_step2),
        R.string.connect_reconnect,
    ),
    "workspace-closed" to ConnectFailureCopyIds(
        "neutral",
        R.string.cf_workspace_closed_badge,
        R.string.cf_workspace_closed_title,
        R.string.cf_workspace_closed_desc,
        R.string.cf_detail_computer,
        listOf(R.string.cf_workspace_closed_step1, R.string.cf_workspace_closed_step2),
        R.string.chat_load_retry,
    ),
    "desktop-disconnected" to ConnectFailureCopyIds(
        "danger",
        R.string.cf_desktop_disconnected_badge,
        R.string.cf_desktop_disconnected_title,
        R.string.cf_desktop_disconnected_desc,
        R.string.cf_detail_service,
        listOf(R.string.cf_desktop_disconnected_step1, R.string.cf_desktop_disconnected_step2),
        R.string.connect_reconnect,
    ),
    "invalid-mobile-connection" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_invalid_mobile_connection_badge,
        R.string.cf_invalid_mobile_connection_title,
        R.string.cf_invalid_mobile_connection_desc,
        R.string.cf_detail_reason,
        listOf(R.string.cf_invalid_mobile_connection_step1, R.string.cf_invalid_mobile_connection_step2),
        R.string.connect_reconnect,
    ),
    "lan-token-expired" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_lan_token_expired_badge,
        R.string.cf_lan_token_expired_title,
        // 同句既有键：zh「电脑端重启后本地连接凭证已更新，请重新扫描电脑上的二维码。」
        R.string.connect_fail_s_lan_auth_body,
        R.string.cf_detail_reason,
        listOf(R.string.cf_lan_token_expired_step1, R.string.cf_lan_token_expired_step2),
        R.string.gate_rescan,
    ),
    "desktop-bootstrap-timeout" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_desktop_bootstrap_timeout_badge,
        R.string.cf_desktop_bootstrap_timeout_title,
        R.string.cf_desktop_bootstrap_timeout_desc,
        R.string.cf_detail_timeout,
        listOf(R.string.cf_desktop_bootstrap_timeout_step1, R.string.cf_desktop_bootstrap_timeout_step2),
        R.string.state_action_retry,
    ),
    "connection-recovery-timeout" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_connection_recovery_timeout_badge,
        R.string.cf_connection_recovery_timeout_title,
        R.string.cf_connection_recovery_timeout_desc,
        R.string.cf_detail_recovery,
        listOf(R.string.cf_connection_recovery_timeout_step1, R.string.cf_connection_recovery_timeout_step2),
        R.string.state_action_retry,
    ),
    "relay-unavailable" to ConnectFailureCopyIds(
        "danger",
        R.string.cf_relay_unavailable_badge,
        R.string.cf_relay_unavailable_title,
        R.string.cf_relay_unavailable_desc,
        R.string.cf_detail_connection,
        listOf(R.string.cf_relay_unavailable_step1, R.string.cf_relay_unavailable_step2),
        R.string.state_action_retry,
    ),
    // 云中继登录门槛（iOS ConnectError.relayAuthRequired 同构）：桌面端二维码是云中继链接，
    // 手机端未登录即此态——登录后自动重连，或改用局域网直连（免登录）。
    "relay-auth-required" to ConnectFailureCopyIds(
        "warning",
        R.string.cf_relay_auth_required_badge,
        R.string.cf_relay_auth_required_title,
        R.string.cf_relay_auth_required_desc,
        R.string.cf_detail_login,
        listOf(R.string.cf_relay_auth_required_step1, R.string.cf_relay_auth_required_step2),
        R.string.login_entry,
    ),
    "unsupported-action" to ConnectFailureCopyIds(
        "neutral",
        R.string.cf_unsupported_action_badge,
        R.string.cf_unsupported_action_title,
        R.string.cf_unsupported_action_desc,
        R.string.cf_detail_limits,
        listOf(R.string.cf_unsupported_action_step1, R.string.cf_unsupported_action_step2),
        R.string.chat_load_retry,
    ),
    "unexpected-error" to ConnectFailureCopyIds(
        "danger",
        R.string.cf_unexpected_error_badge,
        R.string.cf_unexpected_error_title,
        R.string.cf_unexpected_error_desc,
        R.string.cf_detail_error,
        listOf(R.string.cf_unexpected_error_step1, R.string.cf_unexpected_error_step2),
        R.string.state_action_retry,
    ),
)

private const val DEFAULT_REASON = "unexpected-error"

/**
 * ConnectError → 失败文案 reason 映射。
 *
 * P-04 关键分流：
 * - 云中继（[isRelay] == true）遇到 `RelayAuthRequired` 或 `Http(401)` → `"relay-auth-required"`（主 CTA 登录账号）；
 * - 局域网直连（[isRelay] == false）遇到 `Http(401)` → `"lan-token-expired"`（主 CTA 重新扫码配对，绝不误导去登录云账号）。
 */
fun failureReasonForConnectError(
    error: cn.zhupi.android.connection.ConnectError,
    isRelay: Boolean = false,
): String = when (error) {
    is cn.zhupi.android.connection.ConnectError.Http ->
        if (error.status == 401) {
            if (isRelay) "relay-auth-required" else "lan-token-expired"
        } else {
            DEFAULT_REASON
        }
    is cn.zhupi.android.connection.ConnectError.Timeout -> "desktop-bootstrap-timeout"
    is cn.zhupi.android.connection.ConnectError.ProtocolVersion -> DEFAULT_REASON
    is cn.zhupi.android.connection.ConnectError.EmptyWorkspaces -> "workspace-closed"
    is cn.zhupi.android.connection.ConnectError.HandshakeFailed -> DEFAULT_REASON
    is cn.zhupi.android.connection.ConnectError.Transport -> "relay-unavailable"
    is cn.zhupi.android.connection.ConnectError.RelayAuthRequired -> "relay-auth-required"
}

fun failureCopyFor(
    reason: String,
    strings: AppStrings = AppStringsHolder.current,
): ConnectFailureCopy {
    val (matchedReason, ids) = FAILURE_COPY[reason]?.let { reason to it }
        ?: (DEFAULT_REASON to FAILURE_COPY[DEFAULT_REASON]!!)
    return ConnectFailureCopy(
        reason = matchedReason,
        tone = ids.tone,
        badge = strings.get(ids.badge),
        title = strings.get(ids.title),
        description = strings.get(ids.description),
        detailLabel = strings.get(ids.detailLabel),
        nextSteps = ids.nextSteps.map { strings.get(it) },
        action = strings.get(ids.action),
    )
}

fun failureCopyForConnectError(
    error: cn.zhupi.android.connection.ConnectError,
    isRelay: Boolean = false,
    strings: AppStrings = AppStringsHolder.current,
): ConnectFailureCopy =
    failureCopyFor(failureReasonForConnectError(error, isRelay = isRelay), strings)

// MARK: - 失败卡简化呈现层（2026-11-24 交互重构，用户裁决「简化错误信息」）

/**
 * 连接页只剩两个按钮（账号登录 + 重连/扫码），失败卡收敛为
 * 「一行结论 + 一句话」——不再渲染徽标 / mono 错误码 / nextSteps 清单 / 排查行
 * （[ConnectFailureCopy] 全量文案与 [connectFailureHints] 排查行保留为开发者模式的
 * 诊断面与 web 对拍底稿）。文案不出现「云中继 / 中转 / 令牌 / 工作区」等实现词。
 *
 * [ConnectRecovery] 决定次按钮的动作与文案，并决定两个按钮谁是主 CTA
 * （spec L3「唯一主 CTA 随错误类型切换」）。
 */
enum class ConnectRecovery {
    /** 重试连接（次按钮 = 重连，且为主 CTA——登录帮不上忙的错误）。 */
    RECONNECT,

    /** 链接已失效（次按钮 = 扫码重连：扫电脑上最新的二维码）。 */
    RESCAN,

    /** 需要登录 / 换账号（主 CTA = 登录 Z.ai 账号，登录后 autoConnectAfterLogin 自动接管）。 */
    LOGIN,
}

/** 失败 reason → 恢复动作。 */
fun recoveryForConnectFailure(reason: String): ConnectRecovery = when (reason) {
    "relay-auth-required", "device-not-owned" -> ConnectRecovery.LOGIN
    "session-not-found", "invalid-mobile-connection", "lan-token-expired" -> ConnectRecovery.RESCAN
    else -> ConnectRecovery.RECONNECT
}

/** 失败 reason → 一行结论（资源 id；未登记 reason 落通用「连接失败」）。 */
fun connectFailureTitleRes(reason: String): Int = when (reason) {
    "relay-auth-required" -> cn.zhupi.android.app.R.string.connect_fail_s_auth_title
    "device-not-owned" -> cn.zhupi.android.app.R.string.connect_fail_s_owned_title
    "lan-token-expired" -> cn.zhupi.android.app.R.string.connect_fail_s_lan_auth_title
    "session-not-found", "invalid-mobile-connection" -> cn.zhupi.android.app.R.string.connect_fail_s_stale_title
    "session-expired" -> cn.zhupi.android.app.R.string.connect_fail_s_closed_title
    "session-conflict" -> cn.zhupi.android.app.R.string.connect_fail_s_conflict_title
    "workspace-closed", "unsupported-action" -> cn.zhupi.android.app.R.string.connect_fail_s_noproj_title
    "desktop-disconnected" -> cn.zhupi.android.app.R.string.connect_fail_s_offline_title
    "desktop-bootstrap-timeout", "connection-recovery-timeout" -> cn.zhupi.android.app.R.string.connect_fail_s_timeout_title
    "relay-unavailable" -> cn.zhupi.android.app.R.string.connect_fail_s_network_title
    else -> cn.zhupi.android.app.R.string.connect_fail_s_generic_title
}

/** 失败 reason → 一句话解释（资源 id；与 [connectFailureTitleRes] 同分组）。 */
fun connectFailureBodyRes(reason: String): Int = when (reason) {
    "relay-auth-required" -> cn.zhupi.android.app.R.string.connect_fail_s_auth_body
    "device-not-owned" -> cn.zhupi.android.app.R.string.connect_fail_s_owned_body
    "lan-token-expired" -> cn.zhupi.android.app.R.string.connect_fail_s_lan_auth_body
    "session-not-found", "invalid-mobile-connection" -> cn.zhupi.android.app.R.string.connect_fail_s_stale_body
    "session-expired" -> cn.zhupi.android.app.R.string.connect_fail_s_closed_body
    "session-conflict" -> cn.zhupi.android.app.R.string.connect_fail_s_conflict_body
    "workspace-closed", "unsupported-action" -> cn.zhupi.android.app.R.string.connect_fail_s_noproj_body
    "desktop-disconnected" -> cn.zhupi.android.app.R.string.connect_fail_s_offline_body
    "desktop-bootstrap-timeout", "connection-recovery-timeout" -> cn.zhupi.android.app.R.string.connect_fail_s_timeout_body
    "relay-unavailable" -> cn.zhupi.android.app.R.string.connect_fail_s_network_body
    else -> cn.zhupi.android.app.R.string.connect_fail_s_generic_body
}

/**
 * P-04 重连门页主 CTA 严格分流（消除局域网 401 误导跳云登录死循环）：
 * - 云中继 `RelayAuthRequired` 或 `server.relay != null` 下 `Http(401)` → [LOGIN_ZAI]（「登录 Z.ai 账号」）；
 * - 局域网直连（`server.relay == null`）下 `Http(401)` → [RESCAN_PAIR]（「重新扫码配对」）；
 * - 其余断线/网络超时 → [RECONNECT]（「立即重连」）。
 */
enum class GatePrimaryAction {
    LOGIN_ZAI,
    RESCAN_PAIR,
    RECONNECT,
}

fun resolveGatePrimaryAction(
    server: cn.zhupi.android.connection.ServerConfig?,
    error: cn.zhupi.android.connection.ConnectError?,
): GatePrimaryAction {
    val isRelay = server?.relay != null
    return when {
        error is cn.zhupi.android.connection.ConnectError.RelayAuthRequired -> GatePrimaryAction.LOGIN_ZAI
        error is cn.zhupi.android.connection.ConnectError.Http && error.status == 401 ->
            if (isRelay) GatePrimaryAction.LOGIN_ZAI else GatePrimaryAction.RESCAN_PAIR
        else -> GatePrimaryAction.RECONNECT
    }
}

/** P-04「查看离线缓存」诚实化：仅在当前内存确实存在已缓存的非空会话数据时才展示。 */
fun shouldShowOfflineCacheButton(cachedConversationCount: Int): Boolean =
    cachedConversationCount > 0
