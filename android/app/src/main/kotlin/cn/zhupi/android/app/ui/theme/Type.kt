package cn.zhupi.android.app.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

// 字号阶梯：8px 栅格派生。
// 字体栈用系统默认（spec --font-ui 为系统栈零外部依赖；mono 场景后续代码块屏再落 FontFamily.Monospace）。
/**
 * 排版阶（**文本只允许这 8 档**）。
 *
 * 2026-11-24 UIUX 审查：全仓曾 504 处硬编码 `fontSize`、20 种字号（含 6 个 x.5 半档
 * 共 108 处——差 0.5sp 在 400+ ppi 屏肉眼不可辨，却多出 6 个样式）。本轮已把
 * 「9 / 9.5 / 10.5 / 11.5 / 12.5 / 13.5 / 14.5 / 15.5」全部并入最近整数档。
 *
 * 规则：
 * - **文本**（消息、标题、标签、时间戳）只取 [ZhupiFont] 的 8 档；
 * - **字形**（emoji/箭头/图标字符：📌 ↑ ⋯ ✕ ◎ 等）取 [ZhupiGlyph]，按视觉尺寸而非排版阶梯；
 * - 新增字号前先问「能不能用现有档」；确需新档须同时更新本文件与守卫测试
 *   `TypographyScaleGuardTest`。
 */
object ZhupiFont {
    /** 页面标题（22/28）；实际缩放由 MainActivity LocalDensity.fontScale * UiFontScale.multiplier 统一生效，避免二次乘算。 */
    const val display = 22
    /** 页/卡主标题（17/24） */
    const val title = 17
    /** 区块标题、正文强调（15/22） */
    const val subtitle = 15
    /** 消息正文、列表主行（14/22） */
    const val body = 14
    /** 行内次要文本（13/20） */
    const val bodyCompact = 13
    /** 次级说明、时间戳（12/18） */
    const val caption = 12
    /** 芯片文案、徽标（11/16） */
    const val micro = 11
    /** 等宽小字：命令/路径/ID/计数（10/14） */
    const val mono = 10

    /** V-03：品牌核心宋体/衬线标题（Noto Serif CJK SC / Songti -> FontFamily.Serif）。 */
    fun serifTitle(
        size: TextUnit,
        weight: FontWeight = FontWeight.SemiBold,
    ): TextStyle = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = weight,
        fontSize = size,
        lineHeight = when (size.value.toInt()) {
            26 -> 34.sp
            22 -> 28.sp
            20 -> 26.sp
            17 -> 24.sp
            15 -> 22.sp
            14 -> 20.sp
            else -> TextUnit.Unspecified
        },
    )
}

/**
 * G42 界面字号缩放（web uiFontSize.ts 同构，2026-11-25 与 iOS 同步）：localStorage
 * `zcode-ui-font-size-px` 同词面落 SharedPreferences；px clamp 12–20 默认 14——
 * multiplier = px/14 只乘字号 token 基准（ZhupiFont 各档 getter），不动图标/间距/圆角
 * （web applyUiFontSizePx :24 注释同口径）。由 ZhupiApplication.onCreate 装配。
 */
object UiFontScale {
    private const val PREFS_NAME = "zcode.ui.font.v1"
    private const val KEY = "zcode-ui-font-size-px"
    const val DEFAULT_PX = 14
    const val MIN_PX = 12
    const val MAX_PX = 20

    private var prefs: android.content.SharedPreferences? = null
    /** state 背包：LocalDensity 包装处组合内读取，设置改动即重组生效。 */
    private val pxState = androidx.compose.runtime.mutableIntStateOf(DEFAULT_PX)

    fun init(context: android.content.Context) {
        prefs = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        pxState.intValue = normalized(prefs?.getInt(KEY, DEFAULT_PX) ?: DEFAULT_PX)
    }

    var px: Int
        get() = pxState.intValue
        set(value) {
            pxState.intValue = normalized(value)
            prefs?.edit()?.putInt(KEY, pxState.intValue)?.apply()
        }

    private fun normalized(value: Int): Int = value.coerceIn(MIN_PX, MAX_PX)

    /** multiplier = px/14（LocalDensity fontScale 乘数；12–20px → 0.857…1.43）。 */
    val multiplier: Float
        get() = pxState.intValue / DEFAULT_PX.toFloat()

    /** 档位 → 缩放后 sp（取整；multiplier = px/14）。 */
    fun scaled(base: Int): Int = (base * multiplier).toInt()
}

/**
 * F9：响应式代码预览偏好全局容器（默认字号统一 12px，与上游 codePreviewSettings.ts:18-24 一致；
 * 提供 unscaledSp 抵消 LocalDensity.fontScale * UiFontScale.multiplier 的叠加缩放）。
 */
object CodePreviewScale {
    private const val PREFS_NAME = "zcode.code.preview.v1"
    const val DEFAULT_FONT_SIZE_PX = 12
    const val MIN_FONT_SIZE_PX = 12
    const val MAX_FONT_SIZE_PX = 20

    private var prefs: android.content.SharedPreferences? = null
    private val state = androidx.compose.runtime.mutableStateOf(
        cn.zhupi.android.protocol.CodePreviewSettings(
            fontSizePx = DEFAULT_FONT_SIZE_PX,
            showLineNumbers = true,
            // U-09：窄屏移动端未显式设置偏好时默认开启自动换行，告别手势返回冲突
            wrapLongLines = true,
        ),
    )

    /** U-09：窄屏手机（< 600dp）在用户未显式保存偏好时默认开启自动换行。 */
    fun defaultWrapForScreenWidthDp(screenWidthDp: Int): Boolean = screenWidthDp < 600

    fun init(context: android.content.Context) {
        val p = context.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE)
        prefs = p
        val fallbackWrap = defaultWrapForScreenWidthDp(context.resources.configuration.screenWidthDp)
        val wrap = if (p.contains("wrapLongLines")) {
            p.getBoolean("wrapLongLines", fallbackWrap)
        } else {
            fallbackWrap
        }
        state.value = cn.zhupi.android.protocol.CodePreviewSettings(
            fontSizePx = p.getInt("fontSizePx", DEFAULT_FONT_SIZE_PX).coerceIn(MIN_FONT_SIZE_PX, MAX_FONT_SIZE_PX),
            showLineNumbers = p.getBoolean("showLineNumbers", true),
            wrapLongLines = wrap,
        )
    }

    var current: cn.zhupi.android.protocol.CodePreviewSettings
        get() = state.value
        set(value) {
            val clamped = value.copy(
                fontSizePx = value.fontSizePx.coerceIn(MIN_FONT_SIZE_PX, MAX_FONT_SIZE_PX),
            )
            state.value = clamped
            prefs?.edit()
                ?.putInt("fontSizePx", clamped.fontSizePx)
                ?.putBoolean("showLineNumbers", clamped.showLineNumbers)
                ?.putBoolean("wrapLongLines", clamped.wrapLongLines)
                ?.apply()
        }

    /** 将代码预览字号转换为不随 UiFontScale 二次放大的 TextUnit（sp）。 */
    fun fixedSp(px: Int = current.fontSizePx): androidx.compose.ui.unit.TextUnit =
        (px / UiFontScale.multiplier.coerceAtLeast(0.5f)).sp
}

/**
 * 字形尺寸阶（图标字符用；不是排版字号）。
 * 与 [ZhupiFont] 分开是刻意的：把 26sp 的空态图标并进「22 标题档」会缩小图标，
 * 那不是「统一」，是把设计改坏。
 */
object ZhupiGlyph {
    const val inline = 10
    const val sm = 16
    const val md = 20
    const val lg = 26
}

val ZhupiTypography = Typography(
    // V-03：显式覆写 display 三档为品牌宋体（FontFamily.Serif），严防回落 Material 默认 57/45/36sp 无衬线巨字
    displayLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 24.sp,
    ),
    // Title 17/24 w700（导航栏标题、卡片标题、Sheet 标题）
    titleLarge = TextStyle(fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 22.sp),
    // Body 15/22 与 14/22（正文、消息、列表行）
    bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 22.sp),
    // Caption 12/18（摘要、标签）
    bodySmall = TextStyle(fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    // Footnote 11/16 w500（时间戳、元信息；对比度走 --text-3 以上，禁叠 opacity）
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp),
    labelSmall = TextStyle(fontWeight = FontWeight.Medium, fontSize = 10.sp, lineHeight = 14.sp),
)
