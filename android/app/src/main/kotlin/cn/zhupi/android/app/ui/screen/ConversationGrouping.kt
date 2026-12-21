package cn.zhupi.android.app.ui.screen

import cn.zhupi.android.protocol.Conversation
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 会话列表分组（置顶 → 今天 → 昨天 → 更早；组内倒序由 Store 投影保证——
 * RemoteSessionMerge.toConversations 已按 isPinned desc + updatedAt desc 排序并滤归档行）。
 * 纯函数（边界毫秒注入）：JVM 单测回灌分组正确性。
 *
 * 分组标题双语对账（设置里程碑）：[SectionKind] 是渲染面权威（SessionsScreen 经
 * stringResource 取组标题），[ConversationSection.label] 保留为 zh 参考词面（单测
 * 断言与回退兜底）——禁在 UI 层按 label 字符串匹配。
 */
internal enum class SectionKind {
    PINNED,
    TODAY,
    YESTERDAY,
    EARLIER,
}

internal data class ConversationSection(
    val kind: SectionKind,
    val rows: List<Conversation>,
) {
    /** zh 参考词面（单测断言/回退兜底；UI 渲染走 kind → 资源）。 */
    val label: String
        get() = when (kind) {
            SectionKind.PINNED -> SECTION_PINNED
            SectionKind.TODAY -> SECTION_TODAY
            SectionKind.YESTERDAY -> SECTION_YESTERDAY
            SectionKind.EARLIER -> SECTION_EARLIER
        }
}

internal const val SECTION_PINNED = "已置顶"
internal const val SECTION_TODAY = "今天"
internal const val SECTION_YESTERDAY = "昨天"
internal const val SECTION_EARLIER = "更早"

/**
 * 列表视图四档 —— 对齐 web `ProjectSidebarListHeader.tsx:87-102`
 * （按项目 / 按分组 / 最近更新 / 按未读）。
 */
internal enum class ListViewMode { PROJECTS, GROUPED, TIMELINE, UNREAD }

/** 渲染用分区（标题 + 行；groupId 非空表示按分组视图的真实组 id，供 UI 按 id 匹配元数据）。 */
internal data class ListSection(
    val title: String,
    val rows: List<Conversation>,
    val groupId: String? = null,
)

// MARK: 两级分组（web project-sidebar Projects / Tasks 同构，2026-11-23）

/** 项目节点（可折叠）：key = 归属目录全路径（去重键），title = 目录末段（项目名）。 */
internal data class ProjectGroup(
    val key: String,
    val title: String,
    val rows: List<Conversation>,
) {
    /** 项目节点汇总转圈口径 = 有行回合在跑（isRunning，与行指示同一判定；不含后台工作层）。 */
    val runningCount: Int
        get() = rows.count { it.isRunning }

    val unreadCount: Int
        get() = rows.count { it.unreadCount > 0 }
}

/**
 * 项目视图两级看板：置顶（跨项目）→ 项目节点（可折叠）→ 未归属任务。
 * 对齐 web `project-sidebar/index.tsx:273-303` + `PurposeSections.tsx:79-146`（Projects /
 * Tasks 两级），行排序 = 运行中置顶 → 活跃时间降序（web `lib/taskListOrdering.ts:44-71`
 * 子集：running 层恒在非 running 之上，层内 updatedAt 降序）。
 */
internal data class ProjectBoard(
    val pinned: List<Conversation>,
    val projects: List<ProjectGroup>,
    val tasks: List<Conversation>,
)

/**
 * 行排序：运行中置顶 → 活跃时间降序（稳定可预期）。
 *
 * 排序层成员 = [Conversation.isActive]（web `isTaskListRowActive`，
 * `taskListOrdering.ts:66-97 compareTaskListItemsWithRunningFirst` 以它作 running 判定），
 * 含「回合已收口但挂着后台工作」的行——否则两个各跑一个 workflow run 的会话会随 run
 * 进度事件互相换位（web 逐字注释即此）。转圈图标仍只认 [Conversation.isRunning]。
 */
internal fun conversationRowOrder(rows: List<Conversation>): List<Conversation> =
    rows.sortedWith(
        compareByDescending<Conversation> { it.isActive }
            .thenByDescending { it.updatedAt }
            .thenByDescending { it.id },
    )

internal fun projectBoard(
    rows: List<Conversation>,
    pinnedLimit: Int? = PINNED_PAGE_SIZE,
): ProjectBoard {
    val allPinned = conversationRowOrder(rows.filter { it.isPinned })
    val pinned = if (pinnedLimit != null) allPinned.take(pinnedLimit) else allPinned
    val rest = rows.filter { !it.isPinned }
    val projects = rest.filter { !it.projectName.isNullOrBlank() }
        .groupBy { it.directory.trim().ifBlank { it.projectName!! } }
        .entries
        .sortedByDescending { entry -> entry.value.maxOf { it.updatedAt } }
        .map { entry ->
            ProjectGroup(
                key = entry.key,
                title = entry.value.firstOrNull()?.projectName ?: entry.key,
                rows = conversationRowOrder(entry.value),
            )
        }
    val tasks = conversationRowOrder(rest.filter { it.projectName.isNullOrBlank() })
    return ProjectBoard(pinned = pinned, projects = projects, tasks = tasks)
}

/**
 * 按项目分组：置顶恒在最前 → 项目组（组间按组内最新降序）→ 未归属「任务」组。
 * web 口径：`project-sidebar/index.tsx:252-318`（pinned 先渲染；projects 视图按项目分，
 * 无项目的任务落 conversation-section「任务」）。
 */
internal fun projectSections(
    rows: List<Conversation>,
    pinnedTitle: String,
    ungroupedTitle: String,
): List<ListSection> {
    // 置顶区内运行优先（web ProjectTaskRows kind=pinned → compareProjectTaskRows →
    // compareZCodeTaskListItems：运行层恒在非运行之上——2026-11-26 对齐，此前只按
    // updatedAt 导致运行中的置顶行在移动端不居首）
    val pinned = conversationRowOrder(rows.filter { it.isPinned })
    val rest = rows.filter { !it.isPinned }
    val out = ArrayList<ListSection>()
    if (pinned.isNotEmpty()) out.add(ListSection(pinnedTitle, pinned))
    rest.filter { !it.projectName.isNullOrBlank() }
        .groupBy { it.projectName!! }
        .entries
        .sortedByDescending { entry -> entry.value.maxOf { it.updatedAt } }
        .forEach { entry ->
            out.add(ListSection(entry.key, entry.value.sortedByDescending { it.updatedAt }))
        }
    val ungrouped = rest.filter { it.projectName.isNullOrBlank() }.sortedByDescending { it.updatedAt }
    if (ungrouped.isNotEmpty()) out.add(ListSection(ungroupedTitle, ungrouped))
    return out
}

/** 最近更新：单列倒序，不做日期分桶（web `ProjectTaskRows kind=timeline`）。 */
/**
 * G34 置顶 20 上限（web ProjectTaskRows.tsx:112 `kind === "pinned" ? (showAll ?
 * ordered : ordered.slice(0, 20))` 同语义；2026-11-25）：pinnedLimit=null = 全量
 * （「显示更多」翻页后）。
 */
internal const val PINNED_PAGE_SIZE = 20

internal fun pinnedOverflowCount(rows: List<Conversation>, limit: Int = PINNED_PAGE_SIZE): Int =
    rows.count { it.isPinned } - limit

internal fun timelineSections(
    rows: List<Conversation>,
    pinnedTitle: String,
    title: String,
    pinnedLimit: Int? = PINNED_PAGE_SIZE,
): List<ListSection> {
    // 置顶区内运行优先（web kind=pinned → compareProjectTaskRows →
    // compareZCodeTaskListItems 同构；此前只按 updatedAt）
    val allPinned = conversationRowOrder(rows.filter { it.isPinned })
    val pinned = if (pinnedLimit != null) allPinned.take(pinnedLimit) else allPinned
    val rest = rows.filter { !it.isPinned }.sortedByDescending { it.updatedAt }
    val out = ArrayList<ListSection>()
    if (pinned.isNotEmpty()) out.add(ListSection(pinnedTitle, pinned))
    if (rest.isNotEmpty()) out.add(ListSection(title, rest))
    return out
}

/** 按未读：只保留未读（置顶仍独立成区）。 */
/**
 * P-013 / F5 按分组视图：task-groups.read 结构驱动（web TaskGroupedView 同口径）。
 * - 按 `order` 中 `type == "group"` 顺序排列（未在 order 中的组按声明序追加）；
 * - 保留空分组（新建组立即可见）；
 * - 分区携带 `groupId`，避免按 `title` 反查导致重名分组错改他人；
 * - 不在任何组的会话归 fallbackTitle 尾区。
 */
internal fun taskGroupSections(
    rows: List<Conversation>,
    groups: List<cn.zhupi.android.connection.TaskGroupEntry>,
    members: List<cn.zhupi.android.connection.TaskGroupMember>,
    fallbackTitle: String,
    order: List<cn.zhupi.android.connection.TaskGroupOrderEntry> = emptyList(),
): List<ListSection> {
    val byId = rows.associateBy { it.id }
    val orderRank = HashMap<String, Int>()
    var rank = 0
    for (entry in order) {
        if (entry.type == "group" && entry.key !in orderRank) {
            orderRank[entry.key] = rank++
        }
    }
    val orderedGroups = groups.withIndex().sortedWith(
        compareBy<IndexedValue<cn.zhupi.android.connection.TaskGroupEntry>> { orderRank[it.value.id] ?: Int.MAX_VALUE }
            .thenBy { it.index },
    ).map { it.value }

    val out = mutableListOf<ListSection>()
    val assigned = mutableSetOf<String>()
    for (group in orderedGroups) {
        val groupTasks = members.filter { it.groupId == group.id }
        val items = groupTasks.mapNotNull { m -> byId[m.taskId] }
            .sortedByDescending { it.updatedAt }
        assigned.addAll(groupTasks.map { it.taskId })
        out.add(ListSection(group.title, items, groupId = group.id))
    }
    val ungrouped = rows.filter { it.id !in assigned }.sortedByDescending { it.updatedAt }
    if (ungrouped.isNotEmpty()) out.add(ListSection(fallbackTitle, ungrouped, groupId = null))
    return out
}

internal fun unreadSections(
    rows: List<Conversation>,
    pinnedTitle: String,
    title: String,
    emptyTitle: String,
): List<ListSection> {
    // F5：按未读视图仅保留未读会话（置顶区同样只留未读置顶，避免已读置顶刷屏）
    val pinned = conversationRowOrder(rows.filter { it.isPinned && it.unreadCount > 0 })
    val unread = rows.filter { !it.isPinned && it.unreadCount > 0 }.sortedByDescending { it.updatedAt }
    val out = ArrayList<ListSection>()
    if (pinned.isNotEmpty()) out.add(ListSection(pinnedTitle, pinned))
    out.add(ListSection(if (unread.isEmpty()) emptyTitle else title, unread))
    return out
}

internal fun groupConversationsByRecency(
    rows: List<Conversation>,
    todayStartMs: Long,
    yesterdayStartMs: Long,
): List<ConversationSection> {
    // 置顶区内运行优先（web kind=pinned → compareProjectTaskRows 同构）
    val pinned = conversationRowOrder(rows.filter { it.isPinned })
    val rest = rows.filter { !it.isPinned }
    val sections = ArrayList<ConversationSection>(4)
    if (pinned.isNotEmpty()) sections.add(ConversationSection(SectionKind.PINNED, pinned))
    val today = rest.filter { it.updatedAt >= todayStartMs }
    if (today.isNotEmpty()) sections.add(ConversationSection(SectionKind.TODAY, today))
    val yesterday = rest.filter { it.updatedAt >= yesterdayStartMs && it.updatedAt < todayStartMs }
    if (yesterday.isNotEmpty()) sections.add(ConversationSection(SectionKind.YESTERDAY, yesterday))
    val earlier = rest.filter { it.updatedAt < yesterdayStartMs }
    if (earlier.isNotEmpty()) sections.add(ConversationSection(SectionKind.EARLIER, earlier))
    return sections
}

/**
 * 行时间标注：今天 → HH:mm；昨天 → 「昨天」（[yesterdayLabel] 注入，UI 传资源文案）；
 * 更早 → M月d日（[earlierPattern] 注入，en "MMM d"）；无时间（解析失败沉底
 * updatedAt=Long.MIN_VALUE）→ 空串不渲染（乙-9 口径）。
 */
internal fun conversationRowTimeLabel(
    updatedAtMs: Long,
    todayStartMs: Long,
    yesterdayStartMs: Long,
    timeFormat: DateFormat,
    yesterdayLabel: String = SECTION_YESTERDAY,
    earlierPattern: String = "M月d日",
): String = when {
    updatedAtMs <= 0 -> ""
    updatedAtMs >= todayStartMs -> timeFormat.format(Date(updatedAtMs))
    updatedAtMs >= yesterdayStartMs -> yesterdayLabel
    else -> SimpleDateFormat(earlierPattern, Locale.getDefault()).format(Date(updatedAtMs))
}
