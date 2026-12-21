package cn.zhupi.android.app.ui.screen

import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.zhupi.android.app.R
import cn.zhupi.android.app.ui.theme.ZhupiAccent
import cn.zhupi.android.app.ui.theme.ZhupiAlpha
import cn.zhupi.android.app.ui.theme.ZhupiBgInput
import cn.zhupi.android.app.ui.theme.ZhupiBorder
import cn.zhupi.android.app.ui.theme.ZhupiBorderStrong
import cn.zhupi.android.app.ui.theme.ZhupiGlyph
import cn.zhupi.android.app.ui.theme.ZhupiGreen
import cn.zhupi.android.app.ui.theme.ZhupiOnAccent
import cn.zhupi.android.app.ui.theme.ZhupiRadius
import cn.zhupi.android.app.ui.theme.ZhupiSeal
import cn.zhupi.android.app.ui.theme.ZhupiSpacing
import cn.zhupi.android.app.ui.theme.ZhupiText2
import cn.zhupi.android.app.ui.theme.ZhupiText3

/**
 * 设置族（设置/语言/关于/用量统计）共享脚手架与行组件。
 * 设计语言对位 iOS 设置页：分组标题（12sp semibold text3）+ 卡片容器（r-l）+
 * 48dp 行高；identifier 沿用 iOS a11y 词面（12-row-* / 12-*-…）作为 E2E 锚点契约
 * （testTag 承载——Android E2E 基建落位后直接复用同一锚点词表，§5-14 同纪律）。
 */

/** 设置族页面脚手架：状态栏安全区 + 返回钮 + 居中标题（iOS navigationTitle inline 同位）。 */
@Composable
internal fun SettingsPageScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    /// tab 根页（设置主页）传 false：底栏三 tab 就是出入口，左上角返回多余
    /// （2026-11-25 用户裁决，与 iOS 撤「‹ 会话」同批）。二级页保持 true。
    showBack: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            // APP-DIFF[D003] platform: web 用 dvh 视口高度（含地址栏收放）；原生无地址栏，
            // 各屏用 statusBarsPadding/navigationBarsPadding 让出系统栏（安全区 inset 对位）
            .statusBarsPadding()
            .then(if (showBack) Modifier.navigationBarsPadding() else Modifier),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Spacer(Modifier.height(ZhupiSpacing.lg))
            Box(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center),
                )
                if (showBack) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = ZhupiSpacing.sm),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_back),
                            contentDescription = stringResource(R.string.action_back),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                if (trailing != null) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = ZhupiSpacing.sm),
                    ) {
                        trailing()
                    }
                }
            }
            content()
        }
    }
}

/** 分组容器（标题 + 卡片体内行集合）。 */
@Composable
internal fun SettingsGroup(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = ZhupiText3,
            modifier = Modifier.padding(start = ZhupiSpacing.xs, bottom = ZhupiSpacing.sm),
        )
        Column(
            // 卡面与页面底同色（纸），分组靠 12% 墨描边——卡面若再靠「比纸白一档」区分，
            // 真机上整页就是白的（2026-11-24 二次报障）。
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer, ZhupiRadius.large)
                .border(1.dp, ZhupiBorder, ZhupiRadius.large),
        ) {
            content()
        }
    }
}

/** 导航行（标题/副标题 + 右侧值 + chevron；iOS navRow 同构，行高 48dp）。 */
@Composable
internal fun SettingsNavRow(
    title: String,
    subtitle: String?,
    testTagId: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    /// 行首图标（与 iOS rowLeading 同位同义；null = 不占位——仅少数纯文本行；
    /// 2026-11-26 真机反馈「图标风格统一」：emoji → Material Outlined 单色描边）
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(
                if (onClick != null) {
                    Modifier.clickable { onClick() }
                } else {
                    Modifier
                },
            )
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
            .testTag(testTagId),
    ) {
        if (icon != null) {
            // 行首图标（iOS SF Symbols 单色描边同语言；ZhupiAccent，28dp 槽）
            androidx.compose.material3.Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ZhupiAccent,
                modifier = Modifier.width(28.dp),
            )
            Spacer(Modifier.size(ZhupiSpacing.sm))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = ZhupiText3,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        if (value != null) {
            Spacer(Modifier.size(ZhupiSpacing.sm))
            Text(
                text = value,
                fontSize = 12.sp,
                color = ZhupiText3,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
        if (onClick != null) {
            Spacer(Modifier.size(ZhupiSpacing.xs))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = ZhupiText3,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** 开关行（iOS toggleRow 同构：标题/副标题 + 右侧 Switch；副标题可为空）。 */
@Composable
internal fun SettingsToggleRow(
    title: String,
    subtitle: String?,
    isOn: Boolean,
    onToggle: (Boolean) -> Unit,
    testTagId: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    /// 行首图标（与 SettingsNavRow 同位同义）。2026-12-20 模拟器走查：开关行此前无
    /// 图标槽，标题贴卡片左缘、与同卡其它行错位一行（iOS 同位置三行都有图标）。
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
            .testTag(testTagId),
    ) {
        if (icon != null) {
            androidx.compose.material3.Icon(
                imageVector = icon,
                contentDescription = null,
                tint = ZhupiAccent,
                modifier = Modifier.width(28.dp),
            )
            Spacer(Modifier.size(ZhupiSpacing.sm))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = ZhupiText3,
                    maxLines = 2,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = isOn,
            onCheckedChange = onToggle,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedTrackColor = ZhupiAccent,
                checkedThumbColor = ZhupiOnAccent,
                uncheckedTrackColor = ZhupiBgInput,
                uncheckedBorderColor = ZhupiBorderStrong,
            ),
        )
    }
}

/** 选项行（语言页档位：标题 + 选中勾；iOS 12-language-* 行同构）。 */
@Composable
internal fun SettingsCheckRow(
    title: String,
    selected: Boolean,
    testTagId: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { onClick() }
            .padding(horizontal = ZhupiSpacing.md, vertical = ZhupiSpacing.xs)
            .testTag(testTagId),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = null,
                tint = ZhupiAccent,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

/** 等宽说明行（mono 小字；iOS T.mono 对位）。 */
@Composable
internal fun SettingsMonoLine(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
        color = ZhupiText3,
        modifier = modifier,
    )
}

/**
 * V-10：品牌签名「5s lub-dub 朱砂双搏心跳在线点」（连搏两下后静置 ~4s，遵循系统动画缩放 0 降级静态点）。
 */
@Composable
fun HeartbeatOnlineDot(
    isOnline: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!isOnline) {
        Box(
            modifier = modifier
                .size(6.dp)
                .background(ZhupiText3.copy(alpha = ZhupiAlpha.half), CircleShape),
        )
        return
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val reduceMotion = androidx.compose.runtime.remember {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) == 0f
    }
    if (reduceMotion) {
        Box(
            modifier = modifier
                .size(6.dp)
                .background(ZhupiSeal, CircleShape),
        )
        return
    }
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "zhupiLubDub")
    val coreScale = transition.animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.keyframes {
                durationMillis = 5000
                1.0f at 0
                1.24f at 160
                1.0f at 340
                1.18f at 520
                1.0f at 820
                1.0f at 5000
            },
        ),
        label = "lubDubCore",
    )
    val haloScale = transition.animateFloat(
        initialValue = 1f,
        targetValue = 1f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.keyframes {
                durationMillis = 5000
                1.0f at 0
                2.0f at 360
                1.1f at 420
                1.85f at 820
                1.0f at 1050
                1.0f at 5000
            },
        ),
        label = "lubDubHalo",
    )
    val haloAlpha = transition.animateFloat(
        initialValue = 0f,
        targetValue = 0f,
        animationSpec = androidx.compose.animation.core.infiniteRepeatable(
            animation = androidx.compose.animation.core.keyframes {
                durationMillis = 5000
                0f at 0
                ZhupiAlpha.subtle at 160
                0f at 380
                ZhupiAlpha.faint at 540
                0f at 920
                0f at 5000
            },
        ),
        label = "lubDubAlpha",
    )
    Box(
        modifier = modifier.size(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .graphicsLayer {
                    scaleX = haloScale.value
                    scaleY = haloScale.value
                    alpha = haloAlpha.value
                }
                .background(ZhupiSeal, CircleShape),
        )
        Box(
            modifier = Modifier
                .size(6.dp)
                .graphicsLayer {
                    scaleX = coreScale.value
                    scaleY = coreScale.value
                }
                .background(ZhupiSeal, CircleShape),
        )
    }
}

/** 在线探测点（V-10：可达=5s 朱砂心跳点 / 不可达=墨灰 / 未探测=半透墨灰）。 */
@Composable
internal fun ProbeDot(
    reachable: Boolean?,
    modifier: Modifier = Modifier,
) {
    when (reachable) {
        true -> HeartbeatOnlineDot(isOnline = true, modifier = modifier)
        false -> Box(
            modifier = modifier
                .size(6.dp)
                .background(ZhupiText3, CircleShape),
        )
        null -> Box(
            modifier = modifier
                .size(6.dp)
                .background(ZhupiText3.copy(alpha = ZhupiAlpha.half), CircleShape),
        )
    }
}
