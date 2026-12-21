package cn.biuz.android.app.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import cn.biuz.android.app.MainActivity
import cn.biuz.android.app.R
import cn.biuz.android.protocol.Conversation
import cn.biuz.android.protocol.TaskStatus
import cn.biuz.android.store.TaskNotificationContent

/**
 * 会话状态迁移 → 本地通知纯函数状态机（P-01 / P-09：挂接常驻 sessions-index 流）。
 *
 * 核心不变量：
 * 1) 冷启/重连首帧非空快照仅建立基线（[seeded] = true），绝不炸历史遗留待批或已完成任务通知；
 * 2) 基线建立后：
 *    - 待批计数 `0 → N`（或已有待批会话换了新的 `pendingInteractionId`）→ [TaskStatus.waiting] 时效提醒；
 *    - 基线后新创建的会话（`updatedAt >= startedAtMs`）首次出现即携带 `pendingApprovalCount > 0` → 同样触发；
 *      历史跨工作区回填行（`updatedAt < startedAtMs`）首次并入仅入基线不误报；
 *    - 运行态会话 `isRunning: true → false`（且无挂起待批）→ [TaskStatus.done] / [TaskStatus.failed]；
 * 3) `dedupKey` 3 秒滑动窗口去重（对齐 [TaskNotificationContent] KDoc 口径）。
 */
class ConversationNotificationTracker(
    private val startedAtMs: Long = System.currentTimeMillis(),
    private val dedupWindowMs: Long = 3_000L,
) {
    private data class Baseline(
        val pendingApprovalCount: Int,
        val pendingInteractionId: String?,
        val isRunning: Boolean,
        val isFailed: Boolean,
    )

    private var seeded = false
    private val baseline = HashMap<String, Baseline>()
    private val recentSentAt = HashMap<String, Long>()

    val isSeeded: Boolean
        get() = seeded

    fun reset() {
        seeded = false
        baseline.clear()
        recentSentAt.clear()
    }

    fun onSnapshot(
        conversations: List<Conversation>,
        /** 空标题兜底（UI 层传本地化文案，context.getString；纯状态机不持 Android 依赖） */
        fallbackTaskTitle: String,
        nowMs: Long = System.currentTimeMillis(),
    ): List<TaskNotificationContent> {
        if (!seeded) {
            if (conversations.isEmpty()) return emptyList()
            seeded = true
            for (conv in conversations) {
                baseline[conv.id] = Baseline(
                    pendingApprovalCount = conv.pendingApprovalCount,
                    pendingInteractionId = conv.pendingInteractionId,
                    isRunning = conv.isRunning,
                    isFailed = conv.isFailed,
                )
            }
            return emptyList()
        }

        val results = ArrayList<TaskNotificationContent>()
        for (conv in conversations) {
            val prev = baseline[conv.id]
            baseline[conv.id] = Baseline(
                pendingApprovalCount = conv.pendingApprovalCount,
                pendingInteractionId = conv.pendingInteractionId,
                isRunning = conv.isRunning,
                isFailed = conv.isFailed,
            )

            val title = conv.displayTitle.ifBlank { fallbackTaskTitle }
            val candidate: TaskNotificationContent? = when {
                prev != null && (
                    (prev.pendingApprovalCount == 0 && conv.pendingApprovalCount > 0) ||
                        (conv.pendingApprovalCount > 0 &&
                            !conv.pendingInteractionId.isNullOrBlank() &&
                            conv.pendingInteractionId != prev.pendingInteractionId)
                    ) -> TaskNotificationContent.make(
                    taskID = conv.id,
                    taskTitle = title,
                    status = TaskStatus.waiting,
                    changeSummary = conv.summary,
                    requestID = conv.pendingInteractionId,
                )

                prev == null && conv.pendingApprovalCount > 0 && conv.updatedAt >= startedAtMs ->
                    TaskNotificationContent.make(
                        taskID = conv.id,
                        taskTitle = title,
                        status = TaskStatus.waiting,
                        changeSummary = conv.summary,
                        requestID = conv.pendingInteractionId,
                    )

                prev != null && prev.isRunning && !conv.isRunning && conv.pendingApprovalCount == 0 ->
                    TaskNotificationContent.make(
                        taskID = conv.id,
                        taskTitle = title,
                        status = if (conv.isFailed) TaskStatus.failed else TaskStatus.done,
                        changeSummary = conv.summary,
                    )

                else -> null
            }

            if (candidate != null) {
                val lastAt = recentSentAt[candidate.dedupKey]
                if (lastAt == null || nowMs - lastAt >= dedupWindowMs) {
                    recentSentAt[candidate.dedupKey] = nowMs
                    results.add(candidate)
                }
            }
        }
        return results
    }
}

/** Android 系统通知渠道注册、权限检查与投递。 */
object LocalNotificationNotifier {

    const val EXTRA_OPEN_SESSION_ID = "cn.zhupi.android.extra.OPEN_SESSION_ID"
    private const val CHANNEL_APPROVALS = "zhupi_approvals"
    private const val CHANNEL_TASKS = "zhupi_tasks"
    private const val CHANNEL_RUNNING = "zhupi_running"
    private const val ONGOING_RUNNING_NOTIFICATION_ID = 0x5A485550
    private const val SEAL_ACCENT_ARGB = 0xFFD2402E.toInt()

    fun hasRuntimePostPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 33) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun hasSystemPermission(context: Context): Boolean =
        hasRuntimePostPermission(context) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val approvals = NotificationChannel(
            CHANNEL_APPROVALS,
            context.getString(R.string.notif_channel_approvals_name),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = context.getString(R.string.notif_channel_approvals_desc)
        }
        val tasks = NotificationChannel(
            CHANNEL_TASKS,
            context.getString(R.string.notif_channel_tasks_name),
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = context.getString(R.string.notif_channel_tasks_desc)
        }
        val running = NotificationChannel(
            CHANNEL_RUNNING,
            context.getString(R.string.notif_channel_running_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = context.getString(R.string.notif_channel_running_desc)
            setShowBadge(false)
        }
        manager.createNotificationChannels(listOf(approvals, tasks, running))
    }

    /**
     * P-01：任务运行中静默常驻通知（锁屏/下拉通知栏实时掌控后台任务运行数与待朱批数；全部空闲或关闭通知时自动撤销）。
     */
    @SuppressLint("MissingPermission")
    fun syncOngoingRunningNotification(
        context: Context,
        conversations: List<Conversation>,
        enabled: Boolean,
    ) {
        val manager = NotificationManagerCompat.from(context)
        val runningList = conversations.filter { it.isRunning && !it.isArchived }
        if (!enabled || runningList.isEmpty() || !hasSystemPermission(context)) {
            runCatching { manager.cancel(ONGOING_RUNNING_NOTIFICATION_ID) }
            return
        }
        ensureChannels(context)
        val primary = runningList.first()
        val pendingTotal = conversations.filter { !it.isArchived }.sumOf { it.pendingApprovalCount }
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_SESSION_ID, primary.id)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            ONGOING_RUNNING_NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = if (runningList.size == 1) {
            context.getString(
                R.string.notif_running_single_title,
                primary.displayTitle.ifBlank { context.getString(R.string.notif_fallback_session_title) },
            )
        } else {
            context.resources.getQuantityString(R.plurals.notif_running_multi_title_pl, runningList.size, runningList.size)
        }
        val body = if (pendingTotal > 0) {
            context.resources.getQuantityString(R.plurals.notif_running_with_pending_body_pl, pendingTotal, pendingTotal)
        } else {
            context.getString(R.string.notif_running_clean_body)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_RUNNING)
            .setSmallIcon(R.drawable.ic_stat_seal)
            .setColor(SEAL_ACCENT_ARGB)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(pendingIntent)
            .build()
        runCatching {
            manager.notify(ONGOING_RUNNING_NOTIFICATION_ID, notification)
        }
    }

    @SuppressLint("MissingPermission")
    fun post(context: Context, content: TaskNotificationContent) {
        if (!hasSystemPermission(context)) return
        ensureChannels(context)
        val launchIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_SESSION_ID, content.taskID)
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            content.identifier.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val channelId = if (content.timeSensitive) CHANNEL_APPROVALS else CHANNEL_TASKS
        val priority = if (content.timeSensitive) {
            NotificationCompat.PRIORITY_HIGH
        } else {
            NotificationCompat.PRIORITY_DEFAULT
        }
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_stat_seal)
            .setColor(SEAL_ACCENT_ARGB)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
            .setPriority(priority)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(content.identifier.hashCode(), notification)
        }
    }

    fun openSystemNotificationSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:${context.packageName}")
            }
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }
}
