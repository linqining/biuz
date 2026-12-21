package cn.zhupi.android.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiBgElevated
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3

/**
 * U-11 人话报错与一键自愈 CTA 分类：
 * - [RESYNC_AND_RETRY]：CAS 水位过期 / baseRevision 冲突 → 一键重同步最新会话进度并重试；
 * - [RETRY]：网络超时 / 瞬断 / 文件或分组加载失败 → 一键重试；
 * - [OPEN_FORKED_SESSION]：派生会话创建完成 → 一键打开新会话（默认隐藏裸 `sess_...` UUID）；
 * - [NONE]：需用户在桌面端配合处理的提示（如远端非快进推送需桌面先 pull）。
 */
enum class RecoveryActionKind {
    RESYNC_AND_RETRY,
    RETRY,
    OPEN_FORKED_SESSION,
    NONE,
}

enum class HumanErrorCategory {
    CAS_STALE,
    TIMEOUT,
    DISCONNECTED,
    GIT_LOCK,
    GIT_NOT_REPO,
    GIT_PUSH_REJECTED,
    FILE_NOT_FOUND,
    FILE_GENERIC,
    TASK_GROUPS,
    FORK_CREATED,
    GENERIC,
}

data class HumanErrorPresentation(
    val category: HumanErrorCategory,
    val humanMessage: String,
    val actionKind: RecoveryActionKind,
    val actionLabel: String?,
    /**
     * 开发者模式开启时为可直接联展的技术原因，普通模式下收纳在「详情」折叠项内。
     */
    val technicalDetail: String? = null,
    val inlineTechnicalVisible: Boolean = false,
    val targetSessionId: String? = null,
)

/**
 * 纯函数翻译器（无 Android Context 依赖，便于 JVM 单元测试直接覆盖中英文与自愈 CTA 判定）。
 */
object HumanErrorTranslator {

    private val HOST_PATH_REGEX = Regex(
        """(?:/Users/|/home/|/private/var/|/var/folders/|/tmp/|[A-Za-z]:\\)[^\s'")\]]+""",
    )
    private val RAW_SESSION_UUID_REGEX = Regex(
        """\bsess_[A-Za-z0-9_-]{8,}\b""",
    )
    private val EXCEPTION_CLASS_REGEX = Regex(
        """\b(?:kotlinx\.coroutines\.|java\.[a-z.]+|cn\.zhupi\.[a-z.]+|cn\.biuz\.[a-z.]+)?[A-Z][A-Za-z0-9_]*(?:Exception|Error)\b""",
    )

    fun translate(
        raw: String?,
        developerMode: Boolean = false,
        isEnglish: Boolean = false,
        domainHint: String? = null,
    ): HumanErrorPresentation {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return buildPresentation(
                category = HumanErrorCategory.GENERIC,
                raw = null,
                developerMode = developerMode,
                isEnglish = isEnglish,
            )
        }
        val lower = trimmed.lowercase()
        val hintLower = domainHint?.lowercase().orEmpty()

        val category = when {
            isCasOrWatermarkError(lower) -> HumanErrorCategory.CAS_STALE
            isTimeoutError(lower) -> HumanErrorCategory.TIMEOUT
            isDisconnectedError(lower) -> HumanErrorCategory.DISCONNECTED
            lower.contains("index.lock") || lower.contains("another git process") ->
                HumanErrorCategory.GIT_LOCK
            lower.contains("not a git repository") ->
                HumanErrorCategory.GIT_NOT_REPO
            lower.contains("non-fast-forward") || lower.contains("fetch first") ||
                lower.contains("failed to push some refs") ->
                HumanErrorCategory.GIT_PUSH_REJECTED
            lower.contains("enoent") || lower.contains("no such file") ||
                lower.contains("filenotfound") || lower.contains("not_found") && hintLower == "file" ->
                HumanErrorCategory.FILE_NOT_FOUND
            hintLower == "task_groups" || lower.contains("task-groups") || lower.contains("taskgroups") ->
                HumanErrorCategory.TASK_GROUPS
            hintLower == "file" || hintLower == "git" ||
                lower.contains("remotefilestore") || lower.contains("git ") || lower.contains("git.") ->
                HumanErrorCategory.FILE_GENERIC
            else -> HumanErrorCategory.GENERIC
        }

        return buildPresentation(
            category = category,
            raw = trimmed,
            developerMode = developerMode,
            isEnglish = isEnglish,
        )
    }

    fun translateForkNotice(
        sessionId: String,
        sessionTitle: String? = null,
        developerMode: Boolean = false,
        isEnglish: Boolean = false,
    ): HumanErrorPresentation {
        // 文案单一真相源 = strings_walk_nonui 前置既有键 fork_created_human（zh/en 两表齐备，
        // UI 走查修复轮 2026-12-20 收口）；语言随装机解析口（MainActivity 已包 locale 的
        // base context），[isEnglish] 保留供 actionLabel 兼容调用方传参。
        val strings = AppStringsHolder.current
        val cleanTitle = sessionTitle?.trim()?.takeIf {
            it.isNotEmpty() && !RAW_SESSION_UUID_REGEX.matches(it)
        }
        val human = if (cleanTitle != null) {
            strings.get(R.string.fork_created_human_named_fmt, cleanTitle)
        } else {
            strings.get(R.string.fork_created_human)
        }
        val detail = sessionId.trim().takeIf { it.isNotEmpty() }
        return HumanErrorPresentation(
            category = HumanErrorCategory.FORK_CREATED,
            humanMessage = if (developerMode && detail != null) "$human ($detail)" else human,
            actionKind = RecoveryActionKind.OPEN_FORKED_SESSION,
            actionLabel = if (isEnglish) "Open" else "打开",
            technicalDetail = detail,
            inlineTechnicalVisible = developerMode && detail != null,
            targetSessionId = sessionId,
        )
    }

    fun redactTechnicalNoise(text: String): String =
        text
            .replace(HOST_PATH_REGEX, "<path>")
            .replace(RAW_SESSION_UUID_REGEX, "<session>")
            .replace(EXCEPTION_CLASS_REGEX, "")
            .trim()

    private fun isCasOrWatermarkError(lower: String): Boolean =
        lower.contains("baserevision") ||
            lower.contains("baselogepoch") ||
            lower.contains("guard.stale") ||
            lower.contains("stale_revision") ||
            lower.contains("revision mismatch") ||
            lower.contains("watermark") ||
            lower.contains("cas ") ||
            (lower.contains("stale") && !lower.contains("stale_Element"))

    private fun isTimeoutError(lower: String): Boolean =
        lower.contains("timeoutcancellationexception") ||
            lower.contains("sockettimeoutexception") ||
            lower.contains("timed out") ||
            lower.contains("timeout") ||
            lower.contains("超时")

    private fun isDisconnectedError(lower: String): Boolean =
        lower.contains("not connected") ||
            lower.contains("connection closed") ||
            lower.contains("broken pipe") ||
            lower.contains("epipe") ||
            lower.contains("econnreset") ||
            lower.contains("连接中断") ||
            lower.contains("不在连接态") ||
            lower.contains("未连接")

    private fun buildPresentation(
        category: HumanErrorCategory,
        raw: String?,
        developerMode: Boolean,
        isEnglish: Boolean,
    ): HumanErrorPresentation {
        val humanMessage = when (category) {
            HumanErrorCategory.CAS_STALE ->
                if (isEnglish) "Session updated elsewhere. Sync latest state and retry."
                else "会话已在其他设备更新，请同步最新进度后重试"
            HumanErrorCategory.TIMEOUT ->
                if (isEnglish) "Request timed out. Check network or desktop and retry."
                else "响应超时，网络或桌面端较忙，请稍后重试"
            HumanErrorCategory.DISCONNECTED ->
                if (isEnglish) "Disconnected from desktop. Reconnect to continue."
                else "与桌面端连接已断开，重连后可继续操作"
            HumanErrorCategory.GIT_LOCK ->
                if (isEnglish) "Desktop Git repository is busy (lock held). Retry shortly."
                else "桌面端 Git 仓库正忙（锁文件占用），请稍后重试"
            HumanErrorCategory.GIT_NOT_REPO ->
                if (isEnglish) "Current workspace is not a Git repository"
                else "当前工作区不是 Git 仓库"
            HumanErrorCategory.GIT_PUSH_REJECTED ->
                if (isEnglish) "Remote has new commits. Pull on desktop before pushing."
                else "远端有新提交，请先在桌面端拉取更新后再推送"
            HumanErrorCategory.FILE_NOT_FOUND ->
                if (isEnglish) "File not found or moved on desktop"
                else "文件不存在或已在桌面端移动"
            HumanErrorCategory.FILE_GENERIC ->
                if (isEnglish) "Failed to load files or changes. Please retry."
                else "读取文件或变更失败，请重试"
            HumanErrorCategory.TASK_GROUPS ->
                if (isEnglish) "Failed to load task groups. Please retry."
                else "任务分组加载失败，请重试"
            HumanErrorCategory.FORK_CREATED ->
                if (isEnglish) "Forked chat created"
                else "已创建派生会话"
            HumanErrorCategory.GENERIC -> {
                // 若原始消息已经是简短中文人话且不含异常类名/宿主机路径/reasonCode，保留其语义；否则降噪为通用人话
                val looksCleanHuman = raw != null &&
                    raw.length <= 48 &&
                    !HOST_PATH_REGEX.containsMatchIn(raw) &&
                    !RAW_SESSION_UUID_REGEX.containsMatchIn(raw) &&
                    !EXCEPTION_CLASS_REGEX.containsMatchIn(raw) &&
                    !raw.contains("reasonCode", ignoreCase = true) &&
                    !raw.contains("RPCError", ignoreCase = true) &&
                    !raw.contains("stack", ignoreCase = true)
                if (looksCleanHuman) {
                    raw!!
                } else if (isEnglish) {
                    "Action could not be completed. Please retry."
                } else {
                    "操作未能完成，请重试"
                }
            }
        }

        val actionKind = when (category) {
            HumanErrorCategory.CAS_STALE -> RecoveryActionKind.RESYNC_AND_RETRY
            HumanErrorCategory.TIMEOUT,
            HumanErrorCategory.DISCONNECTED,
            HumanErrorCategory.GIT_LOCK,
            HumanErrorCategory.FILE_NOT_FOUND,
            HumanErrorCategory.FILE_GENERIC,
            HumanErrorCategory.TASK_GROUPS,
            HumanErrorCategory.GENERIC,
            -> RecoveryActionKind.RETRY
            HumanErrorCategory.FORK_CREATED -> RecoveryActionKind.OPEN_FORKED_SESSION
            HumanErrorCategory.GIT_NOT_REPO,
            HumanErrorCategory.GIT_PUSH_REJECTED,
            -> RecoveryActionKind.NONE
        }

        val actionLabel = when (actionKind) {
            RecoveryActionKind.RESYNC_AND_RETRY -> if (isEnglish) "Sync & retry" else "同步并重试"
            RecoveryActionKind.RETRY -> if (isEnglish) "Retry" else "重试"
            RecoveryActionKind.OPEN_FORKED_SESSION -> if (isEnglish) "Open" else "打开"
            RecoveryActionKind.NONE -> null
        }

        val distinctTechnical = raw?.takeIf { it.isNotBlank() && it != humanMessage }
        return HumanErrorPresentation(
            category = category,
            humanMessage = humanMessage,
            actionKind = actionKind,
            actionLabel = actionLabel,
            technicalDetail = distinctTechnical,
            inlineTechnicalVisible = developerMode && distinctTechnical != null,
        )
    }
}

/**
 * 统一人话报错/通知横幅（U-11 + U-07 热区 ≥ 44dp）：
 * - 默认只展示人话摘要 + 一键自愈按钮；
 * - `developerMode = true` 时直接显示 `technicalDetail`；
 * - 普通模式下若有 `technicalDetail`，提供可折叠「详情」开关按需查看。
 */
@Composable
fun HumanErrorBanner(
    presentation: HumanErrorPresentation,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    isWarning: Boolean = false,
    modifier: Modifier = Modifier,
    bannerTag: String? = null,
    actionTag: String? = null,
    dismissTag: String? = null,
) {
    var detailsExpanded by remember(presentation.technicalDetail) { mutableStateOf(false) }
    val accent = when {
        presentation.category == HumanErrorCategory.FORK_CREATED -> ZhupiAccent
        isWarning -> ZhupiOrange
        else -> ZhupiRed
    }
    val borderColor = if (presentation.category == HumanErrorCategory.FORK_CREATED) {
        ZhupiBorderStrong
    } else {
        accent.copy(alpha = ZhupiAlpha.subtle)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgElevated)
            .border(1.dp, borderColor, ZhupiRadius.medium)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
            .then(if (bannerTag != null) Modifier.testTag(bannerTag) else Modifier),
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xxs),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            Text(
                text = presentation.humanMessage,
                fontSize = 12.sp,
                color = if (presentation.category == HumanErrorCategory.FORK_CREATED) ZhupiText2 else ZhupiText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (!presentation.inlineTechnicalVisible && presentation.technicalDetail != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable { detailsExpanded = !detailsExpanded }
                        .padding(horizontal = ZhupiSpacing.xs),
                ) {
                    Text(
                        text = stringResource(
                            if (detailsExpanded) R.string.err_details_hide else R.string.err_details_show,
                        ),
                        fontSize = 11.sp,
                        color = ZhupiText3,
                    )
                }
            }
            if (onAction != null && presentation.actionLabel != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(RoundedCornerShape(ZhupiSpacing.sm))
                        .clickable(onClick = onAction)
                        .padding(horizontal = ZhupiSpacing.sm)
                        .then(if (actionTag != null) Modifier.testTag(actionTag) else Modifier),
                ) {
                    Text(
                        text = presentation.actionLabel,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (presentation.category == HumanErrorCategory.FORK_CREATED) ZhupiAccent else ZhupiSeal,
                    )
                }
            }
            if (onDismiss != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clip(ZhupiRadius.small)
                        .clickable(onClick = onDismiss)
                        .then(if (dismissTag != null) Modifier.testTag(dismissTag) else Modifier),
                ) {
                    Text(
                        text = "✕",
                        fontSize = 12.sp,
                        color = ZhupiText3,
                    )
                }
            }
        }
        val showTechnical = presentation.inlineTechnicalVisible || detailsExpanded
        if (showTechnical && presentation.technicalDetail != null) {
            Text(
                text = presentation.technicalDetail,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = ZhupiText3,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = ZhupiSpacing.xs),
            )
        }
    }
}
