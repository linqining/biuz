package cn.zhupi.android.app.notifications

import cn.zhupi.android.protocol.Conversation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConversationNotificationTrackerTest {

    private fun conv(
        id: String,
        title: String = "重构登录模块",
        summary: String = "修改了 3 个文件",
        updatedAt: Long = 1_000L,
        pendingApprovalCount: Int = 0,
        pendingInteractionId: String? = null,
        isRunning: Boolean = false,
        isFailed: Boolean = false,
    ) = Conversation(
        id = id,
        title = title,
        summary = summary,
        directory = "/workspace/demo",
        updatedAt = updatedAt,
        pendingApprovalCount = pendingApprovalCount,
        pendingInteractionId = pendingInteractionId,
        isRunning = isRunning,
        isFailed = isFailed,
    )

    @Test
    fun coldStartFirstNonEmptySnapshotOnlySeedsBaselineWithoutBombingHistoricalNotifications() {
        val tracker = ConversationNotificationTracker(startedAtMs = 5_000L)
        // 快照未到前的空发射不应提前消耗基线机会
        assertTrue(tracker.onSnapshot(emptyList(), fallbackTaskTitle = "任务会话", nowMs = 5_010L).isEmpty())
        assertFalse(tracker.isSeeded)

        // 首帧非空快照含历史遗留待批与已完成会话：只建基线，通知数必须为 0
        val initial = listOf(
            conv(id = "s-hist-pending", pendingApprovalCount = 2, pendingInteractionId = "req-old"),
            conv(id = "s-hist-done", isRunning = false),
            conv(id = "s-running", isRunning = true),
        )
        assertTrue(tracker.onSnapshot(initial, fallbackTaskTitle = "任务会话", nowMs = 5_100L).isEmpty())
        assertTrue(tracker.isSeeded)

        // 随后历史跨工作区回填（updatedAt < startedAtMs）即使含待批也不误炸
        val withBackfill = initial + conv(
            id = "s-foreign-old",
            updatedAt = 2_000L,
            pendingApprovalCount = 1,
            pendingInteractionId = "req-foreign-old",
        )
        assertTrue(tracker.onSnapshot(withBackfill, fallbackTaskTitle = "任务会话", nowMs = 5_500L).isEmpty())
    }

    @Test
    fun pendingCountZeroToPositiveAndRunningToFinishedEmitNotificationsWithDedup() {
        val tracker = ConversationNotificationTracker(startedAtMs = 10_000L, dedupWindowMs = 3_000L)
        tracker.onSnapshot(
            listOf(
                conv(id = "s1", title = "数据库迁移", isRunning = true, pendingApprovalCount = 0),
                conv(id = "s2", title = "接口联调", isRunning = true, pendingApprovalCount = 0),
            ),
            fallbackTaskTitle = "任务会话",
            nowMs = 10_000L,
        )

        // s1 待批 0 -> 1；s2 运行 -> 完成
        val batch1 = tracker.onSnapshot(
            listOf(
                conv(id = "s1", title = "数据库迁移", isRunning = true, pendingApprovalCount = 1, pendingInteractionId = "req-1"),
                conv(id = "s2", title = "接口联调", isRunning = false, pendingApprovalCount = 0),
            ),
            fallbackTaskTitle = "任务会话",
            nowMs = 11_000L,
        )
        assertEquals(2, batch1.size)
        val waiting = batch1.first { it.taskID == "s1" }
        assertTrue(waiting.timeSensitive)
        assertEquals("等待你的批准", waiting.title)
        val done = batch1.first { it.taskID == "s2" }
        assertFalse(done.timeSensitive)
        assertEquals("任务完成", done.title)

        // 同一 req-1 在后续帧维持 pendingApprovalCount=1 不重复提醒
        val duplicate = tracker.onSnapshot(
            listOf(
                conv(id = "s1", title = "数据库迁移", isRunning = true, pendingApprovalCount = 1, pendingInteractionId = "req-1"),
                conv(id = "s2", title = "接口联调", isRunning = false, pendingApprovalCount = 0),
            ),
            fallbackTaskTitle = "任务会话",
            nowMs = 11_500L,
        )
        assertTrue(duplicate.isEmpty())

        // s1 批完第一个后立刻进入新交互 req-2 → 触发新通知
        val nextReq = tracker.onSnapshot(
            listOf(
                conv(id = "s1", title = "数据库迁移", isRunning = true, pendingApprovalCount = 1, pendingInteractionId = "req-2"),
            ),
            fallbackTaskTitle = "任务会话",
            nowMs = 12_000L,
        )
        assertEquals(1, nextReq.size)
        assertEquals("req-2", nextReq.single().requestID)
    }

    @Test
    fun runningToFailedEmitsFailureNotification() {
        val tracker = ConversationNotificationTracker(startedAtMs = 10_000L)
        tracker.onSnapshot(
            listOf(conv(id = "s-err", title = "构建流水线", isRunning = true)),
            fallbackTaskTitle = "任务会话",
            nowMs = 10_000L,
        )
        val emitted = tracker.onSnapshot(
            listOf(conv(id = "s-err", title = "构建流水线", summary = "编译报错", isRunning = false, isFailed = true)),
            fallbackTaskTitle = "任务会话",
            nowMs = 12_000L,
        )
        assertEquals(1, emitted.size)
        assertEquals("任务失败", emitted.single().title)
        assertTrue(emitted.single().body.contains("构建流水线"))
    }
}
