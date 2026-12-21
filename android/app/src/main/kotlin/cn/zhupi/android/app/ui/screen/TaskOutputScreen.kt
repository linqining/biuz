package cn.zhupi.android.app.ui.screen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.components.ZhupiEmptyState
import cn.zhupi.android.app.ui.components.ZhupiInlineNotice
import cn.zhupi.android.app.ui.common.AppStrings
import cn.zhupi.android.app.ui.theme.ZhupiBg
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import java.util.Locale
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.connection.AppSession
import cn.zhupi.android.protocol.ChatMessage
import cn.zhupi.android.protocol.MessageRole
import cn.zhupi.android.protocol.ToolCallStatus
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.launch

/**
 * 执行输出（模型轨迹）—— iOS `Features/Tasks/TaskOutputView.swift` 的 Android 对位。
 *
 * 数据面全部只读：
 * - 轨迹：`conversation.messages(sessionId)` 的行投影（思考 / 工具 / 回复三类，保序）；
 * - 只读元数据三读：`getTaskConfigOptions` / `getTaskModelSelection` / `getTaskTokenUsage`；
 * - 写面仅「停止任务」（v4 stop，桌面代执行），回执失败原文上屏。
 *
 * v1.39 死 UI 口径：不渲染后台终端分段（移动端无只读 task terminal 接口）。
 */
@Composable
fun TaskOutputScreen(
    session: AppSession,
    sessionId: String,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val surface by session.storeSurface.collectAsStateWithLifecycle()
    val conversationStore = surface.conversation
    val taskStore = surface.task
    var messages by remember { mutableStateOf<List<ChatMessage>>(emptyList()) }
    var configOptions by remember { mutableStateOf<Map<String, String>?>(null) }
    var modelSelection by remember { mutableStateOf<String?>(null) }
    var tokenUsage by remember { mutableStateOf<String?>(null) }
    var showStopConfirm by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var stopError by remember { mutableStateOf<String?>(null) }
    var taskTitleState by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val appStrings = remember(context) { AppStrings { id, args -> context.getString(id, *args) } }

    LaunchedEffect(sessionId) {
        messages = conversationStore.messages(sessionId)
        taskTitleState = runCatching { taskStore.tasks().firstOrNull { it.id == sessionId }?.title }.getOrNull()
        configOptions = runCatching { taskStore.taskConfigOptions(sessionId) }.getOrNull()
        modelSelection = runCatching { taskStore.taskModelSelection(sessionId) }.getOrNull()
        tokenUsage = runCatching {
            taskStore.taskTokenUsage(sessionId)?.let { usage ->
                tokenUsageLine(appStrings, input = usage.input, output = usage.output, total = usage.total)
            }
        }.getOrNull()
        // 行增量：任一事件后重读（内存读，成本低）
        conversationStore.observeConversations().collect {
            messages = conversationStore.messages(sessionId)
        }
    }

    val trajectory = remember(messages) { trajectoryEntries(messages) }
    val taskTitle = taskTitleState

    Column(modifier = Modifier.fillMaxWidth().background(ZhupiBg).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().height(48.dp).padding(horizontal = ZhupiSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "‹",
                fontSize = 26.sp,
                color = ZhupiText,
                modifier = Modifier
                    .clip(ZhupiRadius.small)
                    .clickable { onBack() }
                    .padding(horizontal = ZhupiSpacing.md),
            )
            Text(
                text = stringResource(R.string.task_output_title),
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
            )
        }
        androidx.compose.material3.HorizontalDivider(color = ZhupiBorder)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                // A-D9：edge-to-edge 下滚动容器必须收口在系统导航栏之上（本页未用
                // SettingsPageScaffold，此前只有 statusBarsPadding）——三键导航机型
                // （不透明 48dp 条）滚到底时「停止任务」被导航键压住下半截；手势导航
                // 机型也只剩几像素余量（2026-12-20 小屏模拟器双导航模式实拍）
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(ZhupiSpacing.md),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
        ) {
            Text(
                text = taskTitle ?: stringResource(R.string.task_output_untitled),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = ZhupiText,
            )

            // 只读元数据（连接态三读；nil 不渲染）
            val meta = buildList {
                modelSelection?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.task_output_model, it)) }
                tokenUsage?.let { add(stringResource(R.string.task_output_tokens, it)) }
                configOptions?.takeIf { it.isNotEmpty() }?.let { options ->
                    options.forEach { (key, value) ->
                        // getTaskModelSelection 已给权威模型显示名，选项里的同名行不重复渲染
                        if (key.equals("Model", ignoreCase = true)) return@forEach
                        add("$key · $value")
                    }
                }
            }
            if (meta.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgCard)
                        .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    meta.forEach { line ->
                        Text(text = line, fontSize = 12.sp, color = ZhupiText2)
                    }
                }
            }

            if (trajectory.isEmpty()) {
                ZhupiEmptyState(
                    title = stringResource(R.string.task_output_empty_title),
                    hint = stringResource(R.string.task_output_empty_hint),
                    modifier = Modifier.testTag("07-trajectory-empty"),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgCard)
                        .border(1.dp, ZhupiBorder, ZhupiRadius.medium)
                        .testTag("07-trajectory"),
                ) {
                    trajectory.forEachIndexed { index, entry ->
                        if (index > 0) {
                            androidx.compose.material3.HorizontalDivider(color = ZhupiBorder)
                        }
                        TrajectoryRow(entry)
                    }
                }
            }

            stopError?.let { ZhupiInlineNotice(message = it) }

            TextButton(
                onClick = { showStopConfirm = true },
                enabled = !stopping,
            ) {
                Text(
                    text = stringResource(R.string.task_output_stop),
                    color = ZhupiRed,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }

    if (showStopConfirm) {
        AlertDialog(
            onDismissRequest = { showStopConfirm = false },
            title = { Text(stringResource(R.string.task_output_stop_confirm_title)) },
            text = { Text(stringResource(R.string.task_output_stop_confirm_body)) },
            confirmButton = {
                TextButton(onClick = {
                    showStopConfirm = false
                    stopping = true
                    stopError = null
                    scope.launch {
                        val error = taskStore.stop(sessionId)
                        stopping = false
                        stopError = error
                    }
                }) { Text(stringResource(R.string.task_output_stop)) }
            },
            dismissButton = {
                TextButton(onClick = { showStopConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

/** 轨迹条目（渲染用投影）。kind 是稳定类型键（分派/比较用它），显示文案走 [labelRes] 资源。 */
private data class TrajectoryEntry(
    val id: String,
    val kind: TrajectoryKind,
    val accent: androidx.compose.ui.graphics.Color,
    val text: String,
    val meta: String,
    /** 工具行状态（meta 纯时长；状态词上屏时经 [statusRes] 资源解析） */
    val status: ToolCallStatus? = null,
)

/** 轨迹三类稳定类型键（思考/工具/回复——此前用显示文案 label 当比较键，英文轮会判型失效）。 */
private enum class TrajectoryKind { Thinking, Tool, Reply }

private val TrajectoryKind.labelRes: Int
    get() = when (this) {
        TrajectoryKind.Thinking -> R.string.tool_label_thinking
        TrajectoryKind.Tool -> R.string.tool_label_tool
        TrajectoryKind.Reply -> R.string.tool_label_reply
    }

private fun statusRes(status: ToolCallStatus): Int = when (status) {
    ToolCallStatus.failed -> R.string.status_failed
    ToolCallStatus.running -> R.string.status_running
    else -> R.string.tool_status_done
}

private fun trajectoryEntries(messages: List<ChatMessage>): List<TrajectoryEntry> {
    val entries = ArrayList<TrajectoryEntry>()
    messages.forEach { message ->
        message.thinking?.text?.takeIf { it.isNotBlank() }?.let { thought ->
            entries.add(
                TrajectoryEntry(
                    id = "${message.id}-think",
                    kind = TrajectoryKind.Thinking,
                    accent = androidx.compose.ui.graphics.Color(0xFFA78BFA),
                    text = thought,
                    meta = "",
                ),
            )
        }
        message.toolCall?.let { tool ->
            entries.add(
                TrajectoryEntry(
                    id = "${message.id}-tool",
                    kind = TrajectoryKind.Tool,
                    accent = ZhupiBlue,
                    text = tool.target,
                    meta = tool.duration ?: "",
                    status = tool.status,
                ),
            )
        }
        if (message.role == MessageRole.agent && message.toolCall == null && message.text.isNotBlank()) {
            entries.add(
                TrajectoryEntry(
                    id = "${message.id}-text",
                    kind = TrajectoryKind.Reply,
                    accent = ZhupiText3,
                    text = message.text,
                    meta = "",
                ),
            )
        }
    }
    return entries
}

@Composable
private fun TrajectoryRow(entry: TrajectoryEntry) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.md),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val statusText = entry.status?.let { stringResource(statusRes(it)) }
        val metaText = listOfNotNull(
            statusText,
            entry.meta.takeIf { it.isNotEmpty() },
        ).joinToString(" · ")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.foundation.layout.Box(
                modifier = Modifier.size(6.dp).clip(CircleShape).background(entry.accent),
            )
            Text(
                text = stringResource(entry.kind.labelRes),
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = entry.accent,
            )
            if (metaText.isNotEmpty()) {
                Text(text = metaText, fontSize = 11.sp, color = ZhupiText3)
            }
        }
        if (entry.kind == TrajectoryKind.Reply) {
            // 回复正文走 markdown（与聊天正文同渲染器；iOS TaskOutputView 同款富文本）
            cn.zhupi.android.app.ui.chat.MarkdownText(
                text = entry.text,
                fontSize = 13f,
                codeFontSize = 11f,
            )
        } else {
            Text(
                text = entry.text,
                fontSize = 13.sp,
                lineHeight = 20.sp,
                color = ZhupiText2,
                maxLines = 8,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                style = TextStyle(
                    fontFamily = if (entry.kind == TrajectoryKind.Tool) FontFamily.Monospace else FontFamily.Default,
                ),
            )
        }
    }
}

/**
 * Token 用量行（iOS `TaskOutputView.tokenUsageLine` 同口径）：逐段本地化 + 千分位分组，
 * 段内标签与数值以不换行空格相连——折行只发生在「·」两侧，不会把「合计」与数值拆到
 * 两行（2026-12-20 走查：此前是写死的 "total N · in N · out N"，中文态也直出英文且无分组）。
 */
internal fun tokenUsageLine(strings: AppStrings, input: Int, output: Int, total: Int): String {
    fun grouped(value: Int): String = String.format(Locale.getDefault(), "%,d", value)
    return listOf(
        strings.get(R.string.task_output_tokens_in, grouped(input)),
        strings.get(R.string.task_output_tokens_out, grouped(output)),
        strings.get(R.string.task_output_tokens_total, grouped(total)),
    ).joinToString(" · ") { segment -> unbreakableSegment(segment) }
}

/**
 * 段内禁折行：空格换成不换行空格（拉丁「标签 数值」之间），相邻表意文字之间插词连接符
 * U+2060——CJK 字间本身就是折行点，只换空格会折出「合 / 计 123,456」（iOS 深色轮实证；
 * `TaskOutputView.unbreakableSegment` 同口径）。
 */
internal fun unbreakableSegment(segment: String): String {
    val builder = StringBuilder(segment.length + 4)
    segment.forEachIndexed { index, char ->
        builder.append(if (char == ' ') '\u00A0' else char)
        val next = segment.getOrNull(index + 1)
        if (next != null && char.isIdeographic() && next.isIdeographic()) builder.append('\u2060')
    }
    return builder.toString()
}

private fun Char.isIdeographic(): Boolean {
    val script = Character.UnicodeScript.of(code)
    return script == Character.UnicodeScript.HAN
}
