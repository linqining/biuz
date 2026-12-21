package cn.zhupi.android.app.ui.common

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import cn.zhupi.android.app.ui.theme.ZhupiSpacing

/**
 * 横向可滚行的两端渐隐（UI 走查修复轮 D30-A，2026-12-20）：内容溢出时被裁的末尾胶囊只剩
 * 一道弧、小屏上整枚不可见，且没有任何「可横滑」提示（composer 胶囊行英文态 402dp/
 * 360dp 实拍）。对应一侧仍有被裁内容时，用**宿主底色**画一条渐变盖住边缘；滚到头自动
 * 消失；内容不溢出时零绘制。
 *
 * [backgroundColor] 必须与该行所在容器的底色一致（渐变是叠色不是掩码——Compose 侧
 * `graphicsLayer` 掩码代价高且会裁掉按压态；iOS 同构实现走 `.mask`，不叠色）。
 *
 * **必须排在 `horizontalScroll` 外侧**：`Modifier.horizontalEdgeFade(s, c).horizontalScroll(s)`。
 * 写在内侧时 `drawWithContent` 的 size 是**内容宽**，渐隐矩形按内容坐标落在视口之外——两侧都是
 * 硬切、从未真正渲染（A-D17，2026-12-20 第 10 轮像素复验：composer 胶囊行两侧均为硬边）。
 *
 * **渐变的起止点必须用绘制域（scope）坐标显式给出**（2026-12-21 渲染走查 r22/r6/r7 逐像素
 * 复核定案）：`Brush.horizontalGradient` 默认 `endX = +∞`，区间宽度按画笔求值时拿到的 size
 * 解析——在 `drawWithContent { drawRect(brush, topLeft, Size(fade, h)) }` 里按整个绘制域宽
 * 解析，末尾渐隐矩形落在 alpha ≈ 0.95→1 的区段，等于一条**不透明硬边**（360dp 英文深色实拍：
 * 计划卡短语条 / 表格右缘 底色 35 恒定到切点、之后恒为卡片底色 28）。只把 endX 写成 fade 也
 * 不行——shader 在 scope 坐标里求值：rect 画在 topLeft=(width−fade) 处，区间 [0, fade] 落在
 * 行首，rect 内全被钳制为不透明 end 色（r6 实证：仍硬切）。正确写法 = 末尾侧区间
 * `[size.width − fade, size.width]`、起始侧区间 `[0, fade]`，与 topLeft 同一坐标系。
 */
fun Modifier.horizontalEdgeFade(scroll: ScrollState, backgroundColor: Color): Modifier =
    drawWithContent {
        drawContent()
        val fade = ZhupiSpacing.lg.toPx()
        if (scroll.canScrollBackward) {
            drawRect(
                brush = Brush.linearGradient(
                    colorStops = arrayOf(0f to backgroundColor, 1f to backgroundColor.copy(alpha = 0f)),
                    start = Offset.Zero,
                    end = Offset(fade, 0f),
                ),
                topLeft = Offset(0f, 0f),
                size = Size(fade, size.height),
            )
        }
        if (scroll.canScrollForward) {
            drawRect(
                brush = Brush.linearGradient(
                    colorStops = arrayOf(0f to backgroundColor.copy(alpha = 0f), 1f to backgroundColor),
                    start = Offset(size.width - fade, 0f),
                    end = Offset(size.width, 0f),
                ),
                topLeft = Offset(size.width - fade, 0f),
                size = Size(fade, size.height),
            )
        }
    }
