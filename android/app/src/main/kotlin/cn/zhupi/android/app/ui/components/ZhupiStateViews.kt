package cn.zhupi.android.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.common.horizontalEdgeFade
import cn.zhupi.android.app.ui.theme.ZhupiBgElevated
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBlue
import cn.zhupi.android.app.ui.theme.ZhupiBlueDim
import cn.zhupi.android.app.ui.theme.ZhupiFont
import cn.zhupi.android.app.ui.theme.ZhupiGreen
import cn.zhupi.android.app.ui.theme.ZhupiGreenDim
import cn.zhupi.android.app.ui.theme.ZhupiOrange
import cn.zhupi.android.app.ui.theme.ZhupiOrangeDim
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiRed
import cn.zhupi.android.app.ui.theme.ZhupiRedDim
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3

/**
 * 空态 / 加载态 / 行内提示 —— 三端公共件层（W1 地基）。
 *
 * 对位关系：
 * - 空态  ← web Root 空态分支 + iOS `Components.swift:175 EmptyStateView`
 * - 加载态 ← web `RootStartupLoading` + iOS `Components.swift:217 CenterLoadingView`
 * - 行内提示 ← web 读面 `inlineFailureText` 横幅 / 写面错误行 + iOS 同款横幅
 *
 * 纪律（AGENTS.md §5-12）：读面失败必须「last-good + 失败文案」三态呈现，不得折叠成空态；
 * 写面失败把服务端 `RPCError.message` 原文上屏，禁止只显示本地化兜底文案。
 * 本层只做呈现，不承载业务状态——状态由各 Store/ViewModel 持有。
 */

/** 行内提示的语义档位；色值取 qoder 色板的状态色（Color.kt）。 */
enum class ZhupiNoticeKind { Info, Success, Warning, Error }

@Composable
fun ZhupiEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    icon: ImageVector? = Icons.Outlined.Inbox,
    iconTint: Color = ZhupiText3,
    tag: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(ZhupiSpacing.xl)
            .let { if (tag != null) it.testTag(tag) else it },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(ZhupiBgInput, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
        Text(
            text = title,
            color = ZhupiText,
            style = ZhupiFont.serifTitle(15.sp, FontWeight.SemiBold),
            textAlign = TextAlign.Center,
        )
        if (hint != null) {
            Text(text = hint, color = ZhupiText3, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
        action?.invoke()
    }
}

/** 胶囊搜索框（iOS SearchField 对位：无边框、ZhupiBgInput 实底、搜索/清除图标、44dp 高）。 */
@Composable
fun ZhupiSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    inputTag: String? = null,
    clearTag: String? = null,
) {
    Row(
        modifier = modifier
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(ZhupiBgInput)
            .padding(start = ZhupiSpacing.md, end = ZhupiSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = ZhupiText3,
            modifier = Modifier.size(16.dp),
        )
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 15.sp,
                    color = ZhupiText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = ZhupiText),
                modifier = Modifier
                    .fillMaxWidth()
                    .let { if (inputTag != null) it.testTag(inputTag) else it },
            )
        }
        if (value.isNotEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                    .clip(CircleShape)
                    .clickable { onValueChange("") }
                    .let { if (clearTag != null) it.testTag(clearTag) else it },
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = null,
                    tint = ZhupiText3,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/**
 * 分段选择器（iOS ZSegmentedPicker 对位：ZhupiBgInput 滑槽 + ZhupiBgElevated 滑块）。
 *
 * 标签装得下时等宽分槽（原样不变）；等宽放不下时各槽按标签固有宽度 + 平分余量排布；余量为负
 * （标签总宽已超出行宽）才退为整行横滑（两端渐隐提示）——三档都不截断、不缩字。
 * A-D15（2026-12-20 小屏英文走查）：四段等宽时每槽标签区只有 61–68dp（≤390dp 宽的手机），
 * 「This session」需 ~74dp，被截成「This ses…」。
 */
@Composable
fun <T> ZhupiSegmentedPicker(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String? = null,
    tagForOption: ((Int, T) -> String)? = null,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val textMeasurer = rememberTextMeasurer()
        // 用选中态字重（SemiBold 更宽）量全部标签：切换选中不改变槽宽
        val measureStyle = remember { TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        val labelWidths = remember(options, textMeasurer, measureStyle, density) {
            options.map { (_, label) ->
                with(density) {
                    textMeasurer.measure(AnnotatedString(label), style = measureStyle).size.width.toDp()
                }
            }
        }
        val trackPadding = ZhupiSpacing.xs
        val itemPadding = ZhupiSpacing.sm
        val gap = ZhupiSpacing.xs
        val count = options.size
        // 滑槽内容宽 → 槽位总宽（扣槽间距）；除数下限 1 防 0 选项除零
        val slots = maxWidth - trackPadding * 2 - gap * (count - 1).coerceAtLeast(0)
        val divisor = count.coerceAtLeast(1)
        // 非等宽两档：文字两侧只留 xxs（间距已算进槽宽）
        val inset = ZhupiSpacing.xxs * 2
        val widest = labelWidths.maxOrNull() ?: 0.dp
        // ① 等宽（原样）：最宽标签在等分槽里连同 sm 内边距装得下
        val equalWidth = slots / divisor - itemPadding * 2 >= widest
        // ② 固有宽 + 平分余量；余量 < 0 → ③ 整行横滑
        val share = (slots - inset * count - labelWidths.fold(0.dp) { acc, w -> acc + w }) / divisor
        val scrollable = !equalWidth && share < 0.dp
        val extra = if (scrollable) itemPadding * 2 - inset else share + inset
        val scroll = rememberScrollState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(ZhupiRadius.medium)
                .background(ZhupiBgInput)
                .padding(trackPadding)
                .then(
                    if (scrollable) {
                        Modifier
                            .horizontalEdgeFade(scroll, ZhupiBgInput)
                            .horizontalScroll(scroll)
                    } else {
                        Modifier
                    },
                ),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            options.forEachIndexed { idx, (value, label) ->
                val isSelected = value == selected
                val itemTag = tagForOption?.invoke(idx, value) ?: tagPrefix?.let { "$it-$idx" }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .then(
                            if (equalWidth) Modifier.weight(1f) else Modifier.width(labelWidths[idx] + extra),
                        )
                        .heightIn(min = 40.dp)
                        .clip(ZhupiRadius.small)
                        .background(if (isSelected) ZhupiBgElevated else Color.Transparent)
                        .clickable { onSelect(value) }
                        .padding(
                            horizontal = if (equalWidth) itemPadding else ZhupiSpacing.xxs,
                            vertical = ZhupiSpacing.xs,
                        )
                        .let { if (itemTag != null) it.testTag(itemTag) else it },
                ) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isSelected) ZhupiText else ZhupiText2,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * 全页状态位容器（加载 / 空 / 失败）：占满 Column 的**剩余高度并垂直居中**。
 *
 * 为什么需要：`ZhupiEmptyState` / `ZhupiLoadingState` 自身只有 `fillMaxWidth()`——直接放进
 * `fillMaxSize` 的 Column 里会贴顶渲染。真机在 MCP / 记忆页看到的是一枚 20dp 转圈孤零零
 * 挂在标题下方、下面整屏空白，读作「页面坏了」（2026-11-24 逐屏走查）。
 *
 * 带搜索框/工具条的页面（归档）**不要**用它——那里状态位紧跟工具条才是对的。
 */
@Composable
fun ColumnScope.ZhupiCenteredState(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth().weight(1f),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
fun ZhupiLoadingState(
    modifier: Modifier = Modifier,
    text: String? = null,
    tag: String? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(ZhupiSpacing.xl)
            .let { if (tag != null) it.testTag(tag) else it },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(28.dp),
            color = ZhupiText3,
            strokeWidth = 3.dp,
        )
        if (text != null) {
            Text(text = text, color = ZhupiText3, fontSize = 12.sp)
        }
    }
}

/**
 * 行内提示条：默认挂在与内容同列的流里（不遮挡内容），用于
 * 「读面 last-good + 失败文案」「写面错误行常驻直到成功」两种形态。
 * `onRetry` 非空时右侧出现重试入口。
 */
@Composable
fun ZhupiInlineNotice(
    message: String,
    modifier: Modifier = Modifier,
    kind: ZhupiNoticeKind = ZhupiNoticeKind.Error,
    tag: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    val accent: Color = when (kind) {
        ZhupiNoticeKind.Info -> ZhupiBlue
        ZhupiNoticeKind.Success -> ZhupiGreen
        ZhupiNoticeKind.Warning -> ZhupiOrange
        ZhupiNoticeKind.Error -> ZhupiRed
    }
    val surface: Color = when (kind) {
        ZhupiNoticeKind.Info -> ZhupiBlueDim
        ZhupiNoticeKind.Success -> ZhupiGreenDim
        ZhupiNoticeKind.Warning -> ZhupiOrangeDim
        ZhupiNoticeKind.Error -> ZhupiRedDim
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(surface, ZhupiRadius.small)
            .border(1.dp, accent.copy(alpha = ZhupiAlpha.half), ZhupiRadius.small)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.sm)
            .let { if (tag != null) it.testTag(tag) else it },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(ZhupiSpacing.sm),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .background(accent, CircleShape),
        )
        Text(
            text = message,
            modifier = Modifier.weight(1f),
            color = accent,
            fontSize = 13.sp,
        )
        if (onRetry != null) {
            TextButton(onClick = onRetry) {
                Text(text = stringResource(R.string.state_action_retry), color = accent, fontSize = 13.sp)
            }
        }
    }
}

/**
 * 品牌主印「批」（brand/seal/png/mark-pi-960.png）。
 * 默认端正放置与 iOS ZCodeBrandMark 一致；tilted = true 时保留 −2.5° 印角。
 */
@Composable
fun SealBrandMark(modifier: Modifier = Modifier, size: Dp = 84.dp, tilted: Boolean = false) {
    Image(
        painter = painterResource(R.drawable.brand_seal),
        contentDescription = null,
        modifier = modifier
            .size(size)
            .let { if (tilted) it.rotate(-2.5f) else it },
    )
}

/**
 * 下拉刷新容器（M3 [PullToRefreshBox] 薄封装，2026-12-20 Android 小屏走查 A-D11）：内容随
 * 拉动量 / 刷新态下移 `distanceFraction × positionalThreshold`，刷新指示器落在让出的
 * 间隙里。
 *
 * M3 默认**不**偏移内容——指示器在 isRefreshing 为真的整段时间里直接压在列表首行上
 * （实拍：置顶行标题被转圈盖住；iOS `.refreshable` 的原生行为是内容下移）。下移量在
 * layout 里读 state（随动画逐帧重排），并同步收缩可用高度——内容不会越出容器底边
 * 压到底栏上。
 *
 * **A-D12 指示器卡死根修**：M3 节点只在修饰符元素更新（重组看到 isRefreshing 变化）
 * 时才动画收起。业务刷新若在同一帧内 true→false（`conversations()` 读本地投影
 * 本就是毫秒级——连接越好越必现），重组看到的是「没变」，节点停在阈值位永不收起
 * （2026-12-20 小屏模拟器实拍：指示器 100s+ 不消失，待批页同）。封装在松手回调里
 * 自己把指示器态置真（保证节点至少见到一次 true），待业务态回落后再延一帧交还——
 * 两态都走节点自己的 animateToHidden。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZhupiPullRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val state = rememberPullToRefreshState()
    var released by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(released, isRefreshing) {
        if (released && !isRefreshing) {
            withFrameNanos { } // 让 M3 节点先见到 true 再收
            released = false
        }
    }
    PullToRefreshBox(
        isRefreshing = released || isRefreshing,
        onRefresh = {
            released = true
            onRefresh()
        },
        modifier = modifier,
        state = state,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .layout { measurable, constraints ->
                    // material3 1.3.2：阈值不在 PullToRefreshState 上，取 Defaults 同值（指示器停驻位）
                    val shift = (state.distanceFraction * PullToRefreshDefaults.PositionalThreshold.toPx()).roundToInt()
                    val bounded = constraints.hasBoundedHeight
                    val placeable = measurable.measure(
                        constraints.copy(
                            minHeight = if (bounded) (constraints.minHeight - shift).coerceAtLeast(0) else 0,
                            maxHeight = if (bounded) (constraints.maxHeight - shift).coerceAtLeast(0) else Constraints.Infinity,
                        ),
                    )
                    layout(constraints.maxWidth, if (bounded) constraints.maxHeight else placeable.height) {
                        placeable.place(0, shift)
                    }
                },
            content = content,
        )
    }
}

