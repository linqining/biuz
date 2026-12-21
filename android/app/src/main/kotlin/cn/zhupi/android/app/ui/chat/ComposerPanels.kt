package cn.zhupi.android.app.ui.chat

// composer 共享选行/队列条（模型面板 + 新建会话 sheet 两个宿主同构语言；iOS
// ComposerOptionSheet 模型分节 :417-473 / QueueBarView :1326-1495 直译）。
//
// 三条裁决落点：
// - **复合键勾选跟随点选**（iOS :437-452 注释逐字语义）：选中勾跟随用户点选行
//   （pickedRowKey）；未点选过才按桌面当前绑定预勾（activeProviderId 消歧同名跨套餐）
//   ——此前勾恒按「provider == 桌面绑定」比对，点同名他套餐行勾纹丝不动，观感「选不中」；
// - 行键携「套餐|模型」复合键（同名模型跨套餐按组解析 providerId——裸名表后到覆盖先到，
//   点个人套餐行曾带出体验套餐 providerId，2026-10-08 报障）；
// - 队列条操作失败走常驻错误行（任务口径「失败 3s 气泡一律改常驻」；iOS 3s feedback
//   不复制）。
//
// 纯展示层：回调面全部由宿主注入（零 VM/Store 依赖），JVM 单测不涉及。

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import cn.zhupi.android.app.ui.components.ZhupiSearchField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiBgCard
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiRedDim
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiTabbarBg
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.pressableScale
import cn.zhupi.android.store.ConversationQueueInfo
import cn.zhupi.android.store.ModelPlanGroup
import cn.zhupi.android.store.ModelSelectionInfo

/** 队列条限高（条目多时内部滚动；与审批卡限高同族——键盘在场防顶出屏）。 */
private val QUEUE_BAR_MAX_HEIGHT = 200.dp

/**
 * 模型选行组（getView planGroups 分节 + 复合键勾选；[onPickModel] 收「套餐|模型」
 * 复合键或裸名——分组缺席时裸名直出行键）。
 *
 * 勾选条件（iOS NewConversationSheet :441-452 逐字直译）：
 * - 用户点选过（pickedRowKey != null）：勾跟随点选行；
 * - 未点选过：按桌面当前绑定预勾（model == activeModel 且 provider 复合表与
 *   activeProviderId 一致——同名跨套餐不误勾他组）。
 */
@Composable
fun ModelOptionSection(
    info: ModelSelectionInfo,
    pickedRowKey: String?,
    onPickModel: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // 批4（2026-11-25 与 iOS ModelPickerSheet 同构）：搜索 + 最近使用（cap 3）+
    // 分组（套餐原序 + 「其他」组——models 里不在任一套餐组的模型整组归入其他，
    // web composerPlanGroups.ts:74-120 同语义；此前非套餐 provider（ccgithub 等）
    // 整组消失，行键「其他|模型」经 providerForRowKey 复合表/裸名表兜底解析）
    //
    // **二级下钻（2026-11-29 用户裁决「新建会话模型选择还不是二级菜单，参考 iOS 的修」）**：
    // 此前是全部组 × 全部模型平铺到底——套餐/自定义源多时一条滚动几十行（真机截图：
    // 个人套餐/体验套餐/1yuansol/公司智谱/1yuan_glm/阿里云百炼…整屏列表）。现对齐
    // iOS ModelPickerSheet 结构：一级 = 搜索 + 最近 + **分组下钻行**（组名 + N 个模型 +
    // chevron）；二级 = 返回行 + 该组内模型单选；检索态 = 跨组扁平命中。
    // iOS ModelPickerSheet.swift:9-14 结构注释同源。
    var query by remember { mutableStateOf("") }
    // 下钻中的组（null = 一级）
    var activeGroup by remember { mutableStateOf<ModelPlanGroup?>(null) }
    val recents = remember(info) { ModelRecentsStore.load() }
    // 「其他」组文案展示期解析（remember 块内不能调 stringResource）
    val otherGroupLabel = stringResource(R.string.composer_model_other_group)
    val sections = remember(info, otherGroupLabel) { buildModelSections(info, otherGroupLabel) }
    val trimmed = query.trim()

    if (activeGroup != null) {
        // —— 二级：返回 + 组名 + 组内单选 ——
        val group = activeGroup ?: return
        Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                androidx.compose.material3.TextButton(onClick = { activeGroup = null }) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        tint = ZhupiText,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Text(
                    text = group.plan,
                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold),
                    color = ZhupiText,
                )
            }
            // 组内模型单选（空组回退一级——零模型组不进下钻，见一级 groupRow 门）
            group.models.forEach { model ->
                val rowKey = if (group.plan.isEmpty()) model else "${group.plan}|$model"
                val checked = isModelRowChecked(info, rowKey, model, pickedRowKey)
                OptionRow(
                    title = model,
                    checked = checked,
                    onClick = { onPickModel(rowKey) },
                    testTag = "05-model-row-$rowKey",
                )
            }
        }
        return
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
        ZhupiSearchField(
            value = query,
            onValueChange = { query = it },
            placeholder = stringResource(R.string.composer_model_search),
            inputTag = "05-model-search",
            modifier = Modifier.fillMaxWidth(),
        )
        if (trimmed.isEmpty() && recents.isNotEmpty()) {
            Text(
                text = stringResource(R.string.composer_model_recents),
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                color = ZhupiText3,
                modifier = Modifier.padding(top = ZhupiSpacing.xs),
            )
            recents.forEach { rowKey ->
                val label = info.modelLabelForRowKey(rowKey)
                OptionRow(
                    title = label,
                    checked = isModelRowChecked(info, rowKey, label, pickedRowKey),
                    onClick = { onPickModel(rowKey) },
                    testTag = "05-model-row-recent|$rowKey",
                )
            }
        }
        if (trimmed.isEmpty()) {
            // 一级：分组下钻行（组名 + N 个模型 + chevron）。非空组才可下钻
            //（空组无可选——iOS groupRow 仅渲染非空组同口径）
            sections.filter { it.models.isNotEmpty() }.forEach { group ->
                val groupChecked = group.models.any { model ->
                    val rk = if (group.plan.isEmpty()) model else "${group.plan}|$model"
                    isModelRowChecked(info, rk, model, pickedRowKey)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.medium)
                        .background(ZhupiBgInput)
                        .clickable { activeGroup = group }
                        .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
                        .testTag("05-model-group-${group.plan}"),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = ZhupiText2,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.size(ZhupiSpacing.sm))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = group.plan.ifEmpty { stringResource(R.string.composer_model_other_group) },
                            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
                            color = ZhupiText,
                        )
                        Text(
                            text = pluralStringResource(R.plurals.composer_model_group_count_pl, group.models.size, group.models.size),
                            fontSize = 11.sp,
                            color = ZhupiText3,
                        )
                    }
                    if (groupChecked) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            tint = ZhupiAccent,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                    Spacer(Modifier.size(ZhupiSpacing.xs))
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = ZhupiText3,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        } else {
            // 检索态：跨组扁平命中（行键保留组前缀——provider 解析与正常点选同路）
            var hits = 0
            sections.forEach { group ->
                group.models.filter { it.contains(trimmed, ignoreCase = true) }.forEach { model ->
                    hits++
                    val rowKey = if (group.plan.isEmpty()) model else "${group.plan}|$model"
                    val checked = isModelRowChecked(info, rowKey, model, pickedRowKey)
                    OptionRow(
                        title = model,
                        checked = checked,
                        onClick = { onPickModel(rowKey) },
                        testTag = "05-model-row-$rowKey",
                    )
                }
            }
            if (hits == 0) {
                Text(
                    text = stringResource(R.string.composer_model_no_match),
                    style = TextStyle(fontSize = 12.sp),
                    color = ZhupiText3,
                )
            }
        }
    }
}

/**
 * 模型行选中态判定（兼容套餐复合键与非套餐自定义 provider 裸名表，使用 providerForRowKey 统一解析）。
 */
internal fun isModelRowChecked(
    info: ModelSelectionInfo,
    rowKey: String,
    model: String,
    pickedRowKey: String?,
): Boolean {
    if (pickedRowKey != null) return pickedRowKey == rowKey
    if (model != info.activeModel) return false
    val activeProvider = info.activeProviderId
    if (activeProvider.isNullOrEmpty()) return true
    return info.providerForRowKey(rowKey, model) == activeProvider
}

/**
 * 批4 分组装配（纯函数，可测；iOS groupedSectionModel 同构）：套餐组原序 +
 * 「其他」组（models 里不在任一套餐组的裸名整组归入——组名走 [fallbackGroupLabel]
 * 参数，行键「其他|模型」复合键解析只取末段/裸名兜底，前缀文案本地化不破坏解析；
 * claim 判定 = model ∈ 任一 planGroups[].models）。
 */
internal fun buildModelSections(info: ModelSelectionInfo, fallbackGroupLabel: String): List<ModelPlanGroup> {
    if (info.planGroups.isEmpty()) {
        // 无分组（getView 未带 planGroups）：退化单组直出（iOS :425-432 同构）
        return info.models.map { ModelPlanGroup(plan = "", models = listOf(it)) }
    }
    val claimed = info.planGroups.flatMap { it.models }.toSet()
    val others = info.models.filter { it !in claimed }
    val list = ArrayList<ModelPlanGroup>(info.planGroups)
    // 未归属套餐的模型**按 provider 平铺**（2026-11-25 与 iOS ModelPickerSheet 同裁决：
    // 用户报「只有我的和其他；其他的应该平铺，和我的同级」）：此前全塞进一个「其他」组，
    // 自定义 provider（ccgithub 等）整组没有身份。现按 modelProviders 的 providerId 分桶，
    // 每 provider 自成一档、与套餐组同级；providerId 缺席才落「其他」。
    if (others.isNotEmpty()) {
        val order = ArrayList<String>()
        val buckets = LinkedHashMap<String, MutableList<String>>()
        for (model in others) {
            val key = providerGroupName(info.modelProviders?.get(model), fallbackGroupLabel)
            if (buckets[key] == null) order.add(key)
            buckets.getOrPut(key) { ArrayList() }.add(model)
        }
        for (key in order) list.add(ModelPlanGroup(plan = key, models = buckets[key] ?: emptyList()))
    }
    return list
}

/**
 * providerId → 一级分组名（与 iOS `ModelPickerSheet.providerGroupName` 同表）：
 * 去掉 `provider:` 前缀与 `-plan` 尾；空/未知 → fallback 文案（调用方传资源解析串——
 * 本函数非 Composable，同时充当分桶键，桶内一致即可）。
 */
internal fun providerGroupName(providerId: String?, fallback: String): String {
    val raw = providerId?.trim().orEmpty()
    if (raw.isEmpty()) return fallback
    var name = raw.substringAfterLast(':')
    if (name.endsWith("-plan")) name = name.removeSuffix("-plan")
    return name.ifEmpty { fallback }
}

/** 单套餐分节（节标题 = 套餐名；行键 =「套餐|模型」复合键）。 */
@Composable
private fun ModelPlanRows(
    info: ModelSelectionInfo,
    group: ModelPlanGroup,
    pickedRowKey: String?,
    onPickModel: (String) -> Unit,
) {
    Text(
        text = group.plan,
        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
        color = ZhupiText3,
        modifier = Modifier.padding(top = ZhupiSpacing.xs),
    )
    group.models.forEach { model ->
        val rowKey = "${group.plan}|$model"
        val checked = isModelRowChecked(info, rowKey, model, pickedRowKey)
        OptionRow(title = model, checked = checked, onClick = { onPickModel(rowKey) })
    }
}

/** 思考档选行组（词表按当前模型查询，缺席退化静态梯——宿主拼好传入）。 */
@Composable
fun ThoughtOptionSection(
    levels: List<String>,
    pickedLevel: String?,
    activeLevel: String?,
    onPickThought: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs)) {
        levels.forEach { level ->
            OptionRow(
                title = level,
                checked = level == pickedLevel || (pickedLevel == null && level == activeLevel),
                onClick = { onPickThought(level) },
            )
        }
    }
}

/** 面板行（44pt 热区；选中 = 勾标 + accent 描边，iOS ComposerOptionItem 选中语言同构）。 */
@Composable
private fun OptionRow(
    title: String,
    checked: Boolean,
    onClick: () -> Unit,
    testTag: String? = null,
) {
    // 面板选项行 = 报告 §4.4 第 3 类（行）：按压实，无触觉
    val interaction = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .then(testTag?.let { Modifier.testTag(it) } ?: Modifier)
            .pressableScale(interaction)
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgInput)
            .border(
                1.dp,
                if (checked) ZhupiAccent else ZhupiBorderStrong,
                ZhupiRadius.medium,
            )
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
            color = ZhupiText,
            modifier = Modifier.weight(1f),
        )
        if (checked) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = ZhupiAccent,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** 空清单「重新获取」行（面板不空白死路；iOS reload-model 项 :420-423 同位）。 */
@Composable
fun ModelRefetchRow(onRefetch: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clip(ZhupiRadius.medium)
            .background(ZhupiBgInput)
            .border(1.dp, ZhupiAccent, ZhupiRadius.medium)
            .clickable(onClick = onRefetch)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Refresh,
            contentDescription = null,
            tint = ZhupiAccent,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.size(ZhupiSpacing.sm))
        Text(
            text = stringResource(R.string.composer_model_refetch),
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium),
            color = ZhupiAccent,
        )
    }
}

/**
 * 排队消息条（桌面 composer pending 队列同构：立即 / 编辑 / 删除 / 上移 / 自动排空；
 * iOS QueueBarView :1326-1495 直译，紧贴 composer 上方，无排队不渲染）。
 *
 * [failureText] 非空 = 最近一次队列操作失败/未知态（**常驻**错误行，成功操作即清；
 * 不复制 iOS 3s 自动清除——任务口径「失败 3s 气泡一律改常驻」）。
 */
/**
 * U7：队列拖拽重排锚点计算（对齐上游 ConversationQueuePanel.tsx:88-119）：
 * - 向上拖（fromIndex > overIndex）：插入目标之前 → beforeQueueItemId = targetId
 * - 向下拖（fromIndex < overIndex）：插入目标之后 → beforeQueueItemId = 移出 dragged 后 target 的下一项（无下一项即 null = 队尾）
 */
fun resolveQueueReorderAnchor(
    itemIds: List<String>,
    draggedId: String,
    targetId: String,
): String? {
    val fromIndex = itemIds.indexOf(draggedId)
    val overIndex = itemIds.indexOf(targetId)
    if (fromIndex < 0 || overIndex < 0 || fromIndex == overIndex) return targetId
    if (fromIndex > overIndex) return targetId
    val remaining = itemIds.filter { it != draggedId }
    val overAfterRemoval = remaining.indexOf(targetId)
    if (overAfterRemoval < 0) return null
    return remaining.getOrNull(overAfterRemoval + 1)
}

@Composable
fun QueueBar(
    queue: ConversationQueueInfo,
    failureText: String?,
    onSendNow: (String) -> Unit,
    onEditSave: (String, String) -> Unit,
    onMoveUp: (String) -> Unit,
    onDelete: (String) -> Unit,
    onToggleAutoDrain: (Boolean) -> Unit,
    onBeginEdit: ((String) -> Unit)? = null,
    onCancelEdit: ((String) -> Unit)? = null,
    onReleaseLock: ((String) -> Unit)? = null,
    lockOwner: ((cn.zhupi.android.store.RemoteQueueItem) -> ChatViewModel.QueueEditLockOwner?) = { null },
    activeEditItemId: String? = null,
    /** G13 / U7 长按拖排序：(draggedId, beforeQueueItemId)——null 表示移至队尾 */
    onReorder: (String, String?) -> Unit = { _, _ -> },
    /** U-01 主输入框软键盘展开时自动折叠为紧凑摘要条 */
    forceCollapsed: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var editingItemId by remember { mutableStateOf<String?>(null) }
    var editingText by remember { mutableStateOf("") }
    var manualExpanded by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(forceCollapsed) {
        if (forceCollapsed) manualExpanded = false
    }
    val defaultCollapsed = forceCollapsed || queue.items.size >= 2
    val isCompactSummary = editingItemId == null && defaultCollapsed && !manualExpanded
    androidx.compose.runtime.LaunchedEffect(activeEditItemId) {
        if (activeEditItemId != null && editingItemId != activeEditItemId) {
            editingItemId = activeEditItemId
        } else if (activeEditItemId == null && onBeginEdit != null && editingItemId != null) {
            editingItemId = null
        }
    }
    // G13 拖拽态：拖起项 / 落点行 / 行窗口坐标（onGloballyPositioned 采集）
    var draggingItemId by remember { mutableStateOf<String?>(null) }
    var dropTargetId by remember { mutableStateOf<String?>(null) }
    val rowBounds = remember { mutableMapOf<String, androidx.compose.ui.geometry.Rect>() }
    var dragStartCenterY by remember { mutableStateOf(0f) }
    var dragOffsetY by remember { mutableStateOf(0f) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(ZhupiTabbarBg),
    ) {
        HorizontalDivider(thickness = 1.dp, color = ZhupiBorder)
        if (isCompactSummary) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 44.dp)
                    .clickable { manualExpanded = true }
                    .padding(horizontal = ZhupiSpacing.lg)
                    .testTag("05-queue-summary-strip"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(32.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(ZhupiBgCard)
                        .border(1.dp, ZhupiBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = ZhupiSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.FormatListBulleted,
                        contentDescription = null,
                        tint = ZhupiSeal,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.chat_queue_summary_fmt, queue.items.size),
                        style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = ZhupiText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (!queue.autoDrain) {
                        Text(
                            text = stringResource(R.string.queue_autodrain_off),
                            style = TextStyle(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                            color = cn.zhupi.android.app.ui.theme.ZhupiOrange,
                        )
                    }
                    Text(
                        text = "▾",
                        style = TextStyle(fontSize = 12.sp),
                        color = ZhupiText3,
                    )
                }
            }
            return@Column
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = ZhupiSpacing.lg, vertical = ZhupiSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            // 头行：计数 + 自动排空开关 + 可选收起钮
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.FormatListBulleted,
                    contentDescription = null,
                    tint = ZhupiSeal,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.size(ZhupiSpacing.xs))
                Text(
                    text = stringResource(R.string.queue_title, queue.items.size),
                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                    color = ZhupiText,
                )
                Spacer(Modifier.weight(1f))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                        .clickable { onToggleAutoDrain(!queue.autoDrain) },
                ) {
                    Text(
                        text = if (queue.autoDrain) {
                            stringResource(R.string.queue_autodrain_on)
                        } else {
                            stringResource(R.string.queue_autodrain_off)
                        },
                        style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                        color = if (queue.autoDrain) ZhupiAccent else ZhupiText3,
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(if (queue.autoDrain) ZhupiAccent.copy(alpha = ZhupiAlpha.faint) else ZhupiBgInput)
                            .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
                    )
                }
                if (defaultCollapsed) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .clickable { manualExpanded = false }
                            .padding(horizontal = ZhupiSpacing.xs),
                    ) {
                        Text(
                            text = stringResource(R.string.chat_queue_collapse),
                            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                            color = ZhupiText3,
                        )
                    }
                }
            }
            if (!queue.autoDrain) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(ZhupiRadius.small)
                        .background(cn.zhupi.android.app.ui.theme.ZhupiOrange.copy(alpha = ZhupiAlpha.faint))
                        .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (queue.pauseReason == "error") {
                            stringResource(R.string.queue_paused_error)
                        } else {
                            stringResource(R.string.queue_paused_reason)
                        },
                        style = TextStyle(fontSize = 11.sp),
                        color = cn.zhupi.android.app.ui.theme.ZhupiOrange,
                        modifier = Modifier.weight(1f),
                    )
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                            .clip(ZhupiRadius.small)
                            .clickable { onToggleAutoDrain(true) }
                            .padding(horizontal = ZhupiSpacing.xs)
                            .testTag("05-queue-act-resume"),
                    ) {
                        Text(
                            text = stringResource(R.string.queue_resume_send),
                            style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                            color = ZhupiAccent,
                        )
                    }
                }
            }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = QUEUE_BAR_MAX_HEIGHT)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
        ) {
            queue.items.forEach { item ->
                // G13 长按拖：detectDragGesturesAfterLongPress 起拖（iOS onDrag 同触屏
                // 语义），行中心累计位移定位落点行（window 坐标系一致）；落点行描边
                // 朱磦反馈，松手 onReorder CAS——编辑态行不参与
                val rowModifier = if (editingItemId != null) Modifier else Modifier
                    .onGloballyPositioned { coords ->
                        rowBounds[item.id] = coords.boundsInWindow()
                    }
                    .pointerInput(item.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                draggingItemId = item.id
                                dropTargetId = null
                                dragOffsetY = 0f
                                dragStartCenterY =
                                    (rowBounds[item.id]?.center?.y ?: 0f)
                            },
                            onDrag = { change, amount ->
                                change.consume()
                                dragOffsetY += amount.y
                                val centerY = dragStartCenterY + dragOffsetY
                                dropTargetId = rowBounds.entries
                                    .filter { it.key != draggingItemId }
                                    .firstOrNull { (_, rect) -> centerY in rect.top..rect.bottom }
                                    ?.key
                            },
                            onDragEnd = {
                                val dragged = draggingItemId
                                val target = dropTargetId
                                if (dragged != null && target != null) {
                                    val beforeId = resolveQueueReorderAnchor(
                                        itemIds = queue.items.map { it.id },
                                        draggedId = dragged,
                                        targetId = target,
                                    )
                                    onReorder(dragged, beforeId)
                                }
                                draggingItemId = null
                                dropTargetId = null
                                dragOffsetY = 0f
                            },
                            onDragCancel = {
                                draggingItemId = null
                                dropTargetId = null
                                dragOffsetY = 0f
                            },
                        )
                    }
                val owner = lockOwner(item)
                QueueRow(
                    item = item,
                    canMoveUp = queue.items.firstOrNull()?.id != item.id,
                    rowModifier = rowModifier,
                    isDragging = draggingItemId == item.id,
                    isDropTarget = dropTargetId == item.id && draggingItemId != null,
                    lockedByOther = owner == ChatViewModel.QueueEditLockOwner.Other,
                    editing = editingItemId == item.id,
                    editingText = editingText,
                    onEditingTextChange = { editingText = it },
                    onEditStart = {
                        editingText = item.text
                        if (onBeginEdit != null) {
                            onBeginEdit(item.id)
                        } else {
                            editingItemId = item.id
                        }
                    },
                    onEditCancel = {
                        onCancelEdit?.invoke(item.id)
                        editingItemId = null
                    },
                    onEditSave = {
                        // 空文本禁发（iOS「内容不能为空」同口径的 UI 拦截面——按钮禁用）；
                        // U7：持锁模式下不乐观清 editingItemId，由 VM editQueueItem 成功后清 activeEditItemId 驱动收口，失败可保留编辑内容重试。
                        if (editingText.isNotBlank()) {
                            onEditSave(item.id, editingText)
                            if (onBeginEdit == null) {
                                editingItemId = null
                            }
                        }
                    },
                    onSendNow = { onSendNow(item.id) },
                    onMoveUp = { onMoveUp(item.id) },
                    onDelete = { onDelete(item.id) },
                    onReleaseLock = { onReleaseLock?.invoke(item.id) },
                )
            }
        }
        failureText?.let { text ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(ZhupiRadius.small)
                    .background(ZhupiRedDim)
                    .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = ZhupiRed,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.size(ZhupiSpacing.xs))
                Text(
                    text = text,
                    style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                    color = ZhupiRed,
                )
            }
        }
        }
    }
}

/** 单条排队消息（立即 / 编辑 / 删除 / 上移；guide 模式条目标注）。 */
@Composable
private fun QueueRow(
    item: cn.zhupi.android.store.RemoteQueueItem,
    canMoveUp: Boolean,
    editing: Boolean,
    editingText: String,
    onEditingTextChange: (String) -> Unit,
    onEditStart: () -> Unit,
    onEditCancel: () -> Unit,
    onEditSave: () -> Unit,
    onSendNow: () -> Unit,
    onMoveUp: () -> Unit,
    onDelete: () -> Unit,
    lockedByOther: Boolean = false,
    onReleaseLock: () -> Unit = {},
    /** G13 拖拽宿主 modifier（手势 + 坐标采集；宿主层组装，编辑态传空） */
    rowModifier: Modifier = Modifier,
    isDragging: Boolean = false,
    isDropTarget: Boolean = false,
) {
    if (editing) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = editingText,
                onValueChange = onEditingTextChange,
                textStyle = TextStyle(fontSize = 13.sp, color = ZhupiText),
                modifier = Modifier
                    .weight(1f)
                    .clip(ZhupiRadius.medium)
                    .background(ZhupiBgInput)
                    .border(1.dp, ZhupiBorderStrong, ZhupiRadius.medium)
                    .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.tiny),
                maxLines = 4,
            )
            Spacer(Modifier.size(ZhupiSpacing.sm))
            QueueActionText(
                label = stringResource(R.string.queue_act_save),
                color = ZhupiOnAccent,
                container = ZhupiAccent,
                enabled = editingText.isNotBlank(),
                onClick = onEditSave,
            )
            Spacer(Modifier.size(ZhupiSpacing.xs))
            QueueActionText(
                label = stringResource(R.string.action_cancel),
                color = ZhupiText2,
                container = ZhupiBgInput,
                enabled = true,
                onClick = onEditCancel,
            )
        }
    } else {
        Row(
            verticalAlignment = Alignment.Top,
            modifier = rowModifier
                .fillMaxWidth()
                .clip(ZhupiRadius.medium)
                .background(
                    when {
                        isDropTarget -> ZhupiSeal.copy(alpha = ZhupiAlpha.faint)
                        isDragging -> ZhupiBgInput
                        else -> ZhupiBgCard
                    },
                    ZhupiRadius.medium,
                )
                .border(
                    if (isDropTarget) 1.5.dp else 1.dp,
                    if (isDropTarget) ZhupiSeal else ZhupiBorder,
                    ZhupiRadius.medium,
                )
                .padding(horizontal = ZhupiSpacing.sm, vertical = ZhupiSpacing.sm)
                .testTag("05-queue-row-${item.id}"),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.xs),
                ) {
                    if (item.isCompact) {
                        Text(
                            text = "/compact",
                            style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold),
                            color = ZhupiAccent,
                            modifier = Modifier
                                .background(ZhupiAccent.copy(alpha = ZhupiAlpha.faint), ZhupiRadius.small)
                                .padding(horizontal = ZhupiSpacing.xs, vertical = ZhupiSpacing.xxs),
                        )
                    }
                    val displayText = if (item.isCompact) {
                        val trimmed = item.text.trim()
                        when {
                            trimmed.equals("/compact", ignoreCase = true) -> stringResource(R.string.queue_compact_label)
                            trimmed.startsWith("/compact ", ignoreCase = true) -> trimmed.drop("/compact ".length)
                            else -> trimmed
                        }
                    } else {
                        item.text
                    }
                    if (displayText.isNotEmpty()) {
                        Text(
                            text = displayText,
                            style = TextStyle(fontSize = 12.sp, lineHeight = 16.sp),
                            color = if (lockedByOther) ZhupiText2 else ZhupiText,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (item.isGuide) {
                    Text(
                        text = stringResource(R.string.queue_guide_badge),
                        style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                        color = ZhupiSeal,
                    )
                }
                if (item.attachmentNames.isNotEmpty()) {
                    Text(
                        text = item.attachmentNames.joinToString(" · "),
                        style = TextStyle(fontSize = 10.sp, fontFamily = FontFamily.Monospace),
                        color = ZhupiText3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Spacer(Modifier.width(ZhupiSpacing.xs))
            if (lockedByOther) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.composer_editing_elsewhere),
                        style = TextStyle(fontSize = 11.sp),
                        color = ZhupiText3,
                    )
                    QueueActionText(
                        label = stringResource(R.string.composer_release_lock),
                        color = ZhupiText2,
                        container = ZhupiBgInput,
                        enabled = true,
                        onClick = onReleaseLock,
                    )
                }
            } else {
                // U-07：收敛为「立即」+「⋯」二级菜单，每项触控热区 ≥ 44×44dp
                var rowMenuOpen by remember(item.id) { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    QueueActionText(
                        label = stringResource(R.string.queue_act_send_now),
                        color = ZhupiAccent,
                        container = ZhupiBgInput,
                        enabled = true,
                        onClick = onSendNow,
                    )
                    Box {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
                                .clip(ZhupiRadius.small)
                                .clickable { rowMenuOpen = true }
                                .testTag("05-queue-more-${item.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.MoreHoriz,
                                contentDescription = stringResource(R.string.chat_queue_more),
                                tint = ZhupiText2,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = rowMenuOpen,
                            onDismissRequest = { rowMenuOpen = false },
                        ) {
                            if (!item.isCompact) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.queue_act_edit)) },
                                    onClick = {
                                        rowMenuOpen = false
                                        onEditStart()
                                    },
                                    modifier = Modifier.sizeIn(minHeight = 44.dp),
                                )
                            }
                            if (canMoveUp) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.queue_act_move_up)) },
                                    onClick = {
                                        rowMenuOpen = false
                                        onMoveUp()
                                    },
                                    modifier = Modifier.sizeIn(minHeight = 44.dp),
                                )
                            }
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = stringResource(R.string.queue_act_delete),
                                        color = ZhupiRed,
                                    )
                                },
                                onClick = {
                                    rowMenuOpen = false
                                    onDelete()
                                },
                                modifier = Modifier.sizeIn(minHeight = 44.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 队列行主动作钮（外层 44×44dp 热区，内层紧凑胶囊）。 */
@Composable
private fun QueueActionText(
    label: String,
    color: androidx.compose.ui.graphics.Color,
    container: androidx.compose.ui.graphics.Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = ZhupiSpacing.xxs),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .height(28.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(container)
                .padding(horizontal = ZhupiSpacing.sm),
        ) {
            Text(
                text = label,
                style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold),
                color = if (enabled) color else ZhupiText3,
            )
        }
    }
}
