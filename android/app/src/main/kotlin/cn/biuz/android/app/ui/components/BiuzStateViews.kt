package cn.biuz.android.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.heightIn
import cn.biuz.android.app.R
import cn.biuz.android.app.ui.theme.BiuZAlpha
import cn.biuz.android.app.ui.theme.BiuZBgElevated
import cn.biuz.android.app.ui.theme.BiuZBgInput
import cn.biuz.android.app.ui.theme.BiuZBlue
import cn.biuz.android.app.ui.theme.BiuZBlueDim
import cn.biuz.android.app.ui.theme.BiuZFont
import cn.biuz.android.app.ui.theme.BiuZGreen
import cn.biuz.android.app.ui.theme.BiuZGreenDim
import cn.biuz.android.app.ui.theme.BiuZOrange
import cn.biuz.android.app.ui.theme.BiuZOrangeDim
import cn.biuz.android.app.ui.theme.BiuZRadius
import cn.biuz.android.app.ui.theme.BiuZRed
import cn.biuz.android.app.ui.theme.BiuZRedDim
import cn.biuz.android.app.ui.theme.BiuZSpacing
import cn.biuz.android.app.ui.theme.BiuZText
import cn.biuz.android.app.ui.theme.BiuZText2
import cn.biuz.android.app.ui.theme.BiuZText3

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
enum class BiuzNoticeKind { Info, Success, Warning, Error }

@Composable
fun BiuzEmptyState(
    title: String,
    modifier: Modifier = Modifier,
    hint: String? = null,
    icon: ImageVector? = Icons.Outlined.Inbox,
    iconTint: Color = BiuZText3,
    tag: String? = null,
    action: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(BiuZSpacing.xl)
            .let { if (tag != null) it.testTag(tag) else it },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BiuZSpacing.sm),
    ) {
        if (icon != null) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .background(BiuZBgInput, CircleShape),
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
            color = BiuZText,
            style = BiuZFont.serifTitle(15.sp, FontWeight.SemiBold),
            textAlign = TextAlign.Center,
        )
        if (hint != null) {
            Text(text = hint, color = BiuZText3, fontSize = 12.sp, textAlign = TextAlign.Center)
        }
        action?.invoke()
    }
}

/** 胶囊搜索框（iOS SearchField 对位：无边框、BiuZBgInput 实底、搜索/清除图标、44dp 高）。 */
@Composable
fun BiuzSearchField(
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
            .background(BiuZBgInput)
            .padding(start = BiuZSpacing.md, end = BiuZSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BiuZSpacing.sm),
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = BiuZText3,
            modifier = Modifier.size(16.dp),
        )
        Box(modifier = Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    text = placeholder,
                    fontSize = 15.sp,
                    color = BiuZText3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(fontSize = 15.sp, color = BiuZText),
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
                    tint = BiuZText3,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

/** 分段选择器（iOS ZSegmentedPicker 对位：BiuZBgInput 滑槽 + BiuZBgElevated 滑块）。 */
@Composable
fun <T> BiuzSegmentedPicker(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    tagPrefix: String? = null,
    tagForOption: ((Int, T) -> String)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(BiuZRadius.medium)
            .background(BiuZBgInput)
            .padding(BiuZSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(BiuZSpacing.xs),
    ) {
        options.forEachIndexed { idx, (value, label) ->
            val isSelected = value == selected
            val itemTag = tagForOption?.invoke(idx, value) ?: tagPrefix?.let { "$it-$idx" }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 40.dp)
                    .clip(BiuZRadius.small)
                    .background(if (isSelected) BiuZBgElevated else Color.Transparent)
                    .clickable { onSelect(value) }
                    .padding(horizontal = BiuZSpacing.sm, vertical = BiuZSpacing.xs)
                    .let { if (itemTag != null) it.testTag(itemTag) else it },
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (isSelected) BiuZText else BiuZText2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 全页状态位容器（加载 / 空 / 失败）：占满 Column 的**剩余高度并垂直居中**。
 *
 * 为什么需要：`BiuzEmptyState` / `BiuzLoadingState` 自身只有 `fillMaxWidth()`——直接放进
 * `fillMaxSize` 的 Column 里会贴顶渲染。真机在 MCP / 记忆页看到的是一枚 20dp 转圈孤零零
 * 挂在标题下方、下面整屏空白，读作「页面坏了」（2026-11-24 逐屏走查）。
 *
 * 带搜索框/工具条的页面（归档）**不要**用它——那里状态位紧跟工具条才是对的。
 */
@Composable
fun ColumnScope.BiuzCenteredState(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier.fillMaxWidth().weight(1f),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
fun BiuzLoadingState(
    modifier: Modifier = Modifier,
    text: String? = null,
    tag: String? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(BiuZSpacing.xl)
            .let { if (tag != null) it.testTag(tag) else it },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BiuZSpacing.sm),
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(28.dp),
            color = BiuZText3,
            strokeWidth = 3.dp,
        )
        if (text != null) {
            Text(text = text, color = BiuZText3, fontSize = 12.sp)
        }
    }
}

/**
 * 行内提示条：默认挂在与内容同列的流里（不遮挡内容），用于
 * 「读面 last-good + 失败文案」「写面错误行常驻直到成功」两种形态。
 * `onRetry` 非空时右侧出现重试入口。
 */
@Composable
fun BiuzInlineNotice(
    message: String,
    modifier: Modifier = Modifier,
    kind: BiuzNoticeKind = BiuzNoticeKind.Error,
    tag: String? = null,
    onRetry: (() -> Unit)? = null,
) {
    val accent: Color = when (kind) {
        BiuzNoticeKind.Info -> BiuZBlue
        BiuzNoticeKind.Success -> BiuZGreen
        BiuzNoticeKind.Warning -> BiuZOrange
        BiuzNoticeKind.Error -> BiuZRed
    }
    val surface: Color = when (kind) {
        BiuzNoticeKind.Info -> BiuZBlueDim
        BiuzNoticeKind.Success -> BiuZGreenDim
        BiuzNoticeKind.Warning -> BiuZOrangeDim
        BiuzNoticeKind.Error -> BiuZRedDim
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(surface, BiuZRadius.small)
            .border(1.dp, accent.copy(alpha = BiuZAlpha.half), BiuZRadius.small)
            .padding(horizontal = BiuZSpacing.md, vertical = BiuZSpacing.sm)
            .let { if (tag != null) it.testTag(tag) else it },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BiuZSpacing.sm),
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
