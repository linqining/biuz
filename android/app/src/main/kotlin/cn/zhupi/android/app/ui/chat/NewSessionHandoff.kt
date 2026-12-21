package cn.zhupi.android.app.ui.chat

// 新建会话 → 会话页的一次性交接（iOS `NewConversationHandoffBox`
// NewConversationSheet.swift:1113-1130 / ChatViewModel.swift:803-818 同构）。
//
// **缺陷背景（2026-11-24 任务 4 验收受阻根因）**：
// `performCreateConversation` 只在 `firstInput.text` 非空时携 `modelSelection`
// （RemoteConversationStore.kt:3415-3458），因为空 firstInput 会让桌面开一个空轮。
// 于是「新建会话 sheet 留空描述、只选模型」这条最常见的路径上，**模型选择被整段丢弃**，
// 会话回落桌面默认模型（实测选 ccgithub/deepseek-v4.1-flash → 会话显示 GLM-5.4）。
// iOS 早在 2026-10-07（AGENTS v1.21）就用交接箱修过同一问题：sheet 把选择暂存，
// 会话页 attach 时取出、随**首条 sendText.modelSelection** 下发（上游 sendText schema
// 实证通道），发送成功清除、失败保留重试。Android 此前从未移植。
//
// 本文件只承载暂存语义（进程内、按 sessionId 键控、取走即清）；不承载业务判断。

import cn.zhupi.android.store.NewSessionModelSelection

internal data class StagedNewAttachment(
    val name: String,
    val mediaType: String,
    val data: ByteArray,
)

/** 交接内容：会话前模型/思考选择 + 待补发草稿 + 预选附件。 */
internal data class NewSessionHandoff(
    val draftText: String = "",
    val attachments: List<StagedNewAttachment> = emptyList(),
    val modelSelection: NewSessionModelSelection? = null,
)

/** 进程内交接箱（按 sessionId 键控，take 即清——一次性）。 */
internal object NewSessionHandoffBox {
    private val pending = java.util.concurrent.ConcurrentHashMap<String, NewSessionHandoff>()

    fun deposit(handoff: NewSessionHandoff, forSessionId: String) {
        if (forSessionId.isEmpty()) return
        pending[forSessionId] = handoff
    }

    /** 取走即清（幂等：重复调用返回 null）。 */
    fun take(forSessionId: String): NewSessionHandoff? {
        if (forSessionId.isEmpty()) return null
        return pending.remove(forSessionId)
    }

    /** 测试/降级用：清空。 */
    fun clear() = pending.clear()
}

/**
 * P-08：文件树 / 文件预览 / Diff 列表点「引用到对话 (@)」→ 回退到当前活跃会话输入框的交接箱。
 * 支持响应式监听 [version]，会话页恢复前台或流触发时立即 drain 并追加到 composer 草稿。
 */
object ChatMentionHandoffBox {
    private val lock = Any()
    private val pendingBySession = LinkedHashMap<String, MutableList<String>>()
    private val _version = kotlinx.coroutines.flow.MutableStateFlow(0L)
    val version: kotlinx.coroutines.flow.StateFlow<Long> = _version

    fun deposit(sessionId: String, mentionToken: String) {
        val cleanSession = sessionId.trim()
        val cleanToken = mentionToken.trim()
        if (cleanSession.isEmpty() || cleanToken.isEmpty()) return
        synchronized(lock) {
            pendingBySession.getOrPut(cleanSession) { mutableListOf() }.add(cleanToken)
            _version.value = _version.value + 1L
        }
    }

    fun drain(sessionId: String): List<String> {
        val cleanSession = sessionId.trim()
        if (cleanSession.isEmpty()) return emptyList()
        synchronized(lock) {
            val items = pendingBySession.remove(cleanSession) ?: return emptyList()
            return items.toList()
        }
    }

    fun clear() {
        synchronized(lock) {
            pendingBySession.clear()
            _version.value = 0L
        }
    }
}
