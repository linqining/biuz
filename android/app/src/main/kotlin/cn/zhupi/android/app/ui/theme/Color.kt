package cn.zhupi.android.app.ui.theme

import androidx.compose.ui.graphics.Color

// 色板 —— **朱批印系**（2026-11-21 朱批品牌升级，原「ZCode web 对齐板」作废；出处 brand/seal/README.md，
// 与 iOS Theme.swift 同构映射）：
//   light: 纸底 #F7F3EC · 卡=纸 · 输入 #EFE9DF · 正文墨 #17181A（次级 62% / 最弱 40%）
//   dark : 墨底 #17181A · 卡 #1C1D20 · 面 #232428 · 正文纸 #F7F3EC（次级 62% / 最弱 30%）
//   印色 : 朱磦 #D2402E（加深 #B03020）——盖章/审批/品牌位专用，destructive red 分工不变
//   状态色族沿用 web 口径：running #46bf72 / attention #ff8a30 等。
//
// 【P-003 主题切换】此前所有色是**顶层常量**（650 处引用）→ 无法切浅色。现改为
// 顶层 getter 读 [ZhupiColors.current]（调色板快照），[ZhupiTheme] 在组合前写入对应档：
// **650 处引用点零改动**，且切换外观即全局换肤。

/** 一套完整色板（dark / light 各一份）。 */
data class ZhupiPalette(
    val isDark: Boolean,
    val bg: Color,
    val bgCard: Color,
    val bgElevated: Color,
    val bgInput: Color,
    val bgCode: Color,
    val bgTerm: Color,
    val border: Color,
    val borderStrong: Color,
    val text: Color,
    val text2: Color,
    val text3: Color,
    val accent: Color,
    val accentPress: Color,
    val accentDim: Color,
    val onAccent: Color,
    val green: Color,
    val greenDim: Color,
    val blue: Color,
    val blueDim: Color,
    val orange: Color,
    val onOrange: Color,
    val orangeDim: Color,
    val red: Color,
    val redDim: Color,
    val add: Color,
    val del: Color,
    val lightAccent: Color,
    val seal: Color,
    val sealPress: Color,
    val sealDim: Color,
    val onSeal: Color,
    val codeKeyword: Color,
    val codeString: Color,
    val codeNumber: Color,
    val codeComment: Color,
)

val ZhupiDarkPalette = ZhupiPalette(
    isDark = true,
    bg = Color(0xFF17181A), // 墨底（印系）
    bgCard = Color(0xFF1C1D20), // 卡
    bgElevated = Color(0xFF232428), // 浮层/Sheet
    bgInput = Color(0xFF222326), // 输入底
    bgCode = Color(0xFF1B1C1F), // 代码块底
    bgTerm = Color(0xFF131416), // 终端底
    border = Color(0x1FF7F3EC), // 纸 12% alpha
    borderStrong = Color(0x2EF7F3EC), // 纸 18% alpha
    text = Color(0xFFF7F3EC),
    text2 = Color(0x9EF7F3EC),
    text3 = Color(0x4DF7F3EC),
    accent = Color(0xFFF0EDE6),
    accentPress = Color(0xFFD8D5CE),
    accentDim = Color(0x1AF7F3EC),
    onAccent = Color(0xFF17181A),
    green = Color(0xFF46BF72),
    greenDim = Color(0x2446BF72),
    blue = Color(0xFF60A5FA),
    blueDim = Color(0x2460A5FA),
    orange = Color(0xFFFF8A30),
    onOrange = Color(0xFF1A0F00),
    orangeDim = Color(0x24FF8A30),
    red = Color(0xFFFF6467),
    redDim = Color(0x24FF6467),
    add = Color(0xFF22C55E),
    del = Color(0xFFFF6467),
    lightAccent = Color(0xFF17181A),
    seal = Color(0xFFD2402E), // 朱磦（印系主印色）
    sealPress = Color(0xFFB03020), // 朱磦加深（按压）
    sealDim = Color(0x29D2402E), // 朱磦 16% alpha（深档 dim）
    onSeal = Color(0xFFF7F3EC), // 印面纸字
    codeKeyword = Color(0xFFC792FF), // 对齐 iOS Theme.swift T.codeKw dark（#1B1C1F 底对比度 7.29:1）
    codeString = Color(0xFF46BF72), // 对齐 iOS Theme.swift T.green dark（对比度 7.27:1）
    codeNumber = Color(0xFFFF8A30), // 对齐 iOS Theme.swift T.orange dark（对比度 7.25:1）
    codeComment = Color(0xFF8A8F98), // 钤灰（对比度 5.24:1 ≥ 4.5:1）
)

val ZhupiLightPalette = ZhupiPalette(
    isDark = false,
    // 纸值沿革（防横跳，与 iOS Theme.swift 同口径）：#F7F3EC（品牌原值）→ 2026-11-24
    // 加深 #F2EADB（用户三报「不是纸色」）→ 2026-11-25 用户看 iOS 实机报「太深」裁定
    // 回退 #F7F3EC，品牌档（brand/seal/README.md）同步回写、图标/启动资产同管线重导。
    // 「读作白」若再报，处置方向=卡面描边/层次另案，不再单改纸基值。
    bg = Color(0xFFF7F3EC),
    // 卡面/浮层必须**肉眼是纸**（2026-11-24 二次报障「实际看到的是白屏，和你截图的纸色不一样」）：
    // 上一版卡面取 #FBF8F2（离纯白只有 4/7/13 阶）、浮层 #FDFBF6（2/4/9 阶）——像素采样
    // 有差、眼睛看着就是白；而设置/用量/归档/新建会话这些页几乎整屏由卡面铺成，于是
    // 「页面是纸、满屏是白」。现按品牌文档原话执行：**同一张纸，层次靠描边不靠白度差**——
    // 卡面直接与页面底同色 #F7F3EC，浮层只比纸亮 3 阶（远低于白的感知阈值）。
    bgCard = Color(0xFFF7F3EC),
    bgElevated = Color(0xFFFAF7F0),
    bgInput = Color(0xFFEFE9DF), // 纸·暗一档（输入槽仍需可辨的下沉感）
    bgCode = Color(0xFFF1ECE3),
    bgTerm = Color(0xFFF2EEE6),
    border = Color(0x2417181A), // 墨 14% alpha（浅档强化纸卡边界，与 iOS/小程序 14% 同源）
    borderStrong = Color(0x2E17181A), // 墨 18% alpha
    text = Color(0xFF17181A),
    text2 = Color(0x9E17181A),
    text3 = Color(0x6617181A), // light 档最弱 40%
    accent = Color(0xFF17181A),
    accentPress = Color(0xFF000000),
    accentDim = Color(0x1A17181A),
    onAccent = Color(0xFFF7F3EC),
    green = Color(0xFF16A34A),
    greenDim = Color(0x1A16A34A),
    blue = Color(0xFF3B82F6),
    blueDim = Color(0x1A3B82F6),
    orange = Color(0xFFB45309),
    onOrange = Color(0xFFFFFFFF),
    orangeDim = Color(0x1AB45309),
    red = Color(0xFFDC2626),
    redDim = Color(0x1ADC2626),
    add = Color(0xFF16A34A),
    del = Color(0xFFDC2626),
    lightAccent = Color(0xFFF0EDE6),
    seal = Color(0xFFD2402E),
    sealPress = Color(0xFFB03020),
    sealDim = Color(0x1AD2402E), // 朱磦 10% alpha（浅档 dim）
    onSeal = Color(0xFFF7F3EC),
    codeKeyword = Color(0xFF7C3AED), // 对齐 iOS Theme.swift T.codeKw light（#F1ECE3 底对比度 4.84:1）
    codeString = Color(0xFF166534), // 浅档深绿（#F1ECE3 底对比度 6.08:1）
    codeNumber = Color(0xFF9A3412), // 浅档深琥珀（#F1ECE3 底对比度 5.86:1）
    codeComment = Color(0xFF5C6068), // 浅档墨灰（#F1ECE3 底对比度 5.36:1）
)

/** 当前生效调色板（Compose Snapshot 状态驱动 + [LocalZhupiPalette]，切换外观即 100% 触发即时重组）。 */
object ZhupiColors {
    private val state = androidx.compose.runtime.mutableStateOf(ZhupiLightPalette)

    var current: ZhupiPalette
        get() = state.value
        set(value) {
            if (state.value !== value) {
                state.value = value
            }
        }
}

val LocalZhupiPalette = androidx.compose.runtime.compositionLocalOf { ZhupiLightPalette }

val ZhupiBg: Color get() = ZhupiColors.current.bg
val ZhupiBgCard: Color get() = ZhupiColors.current.bgCard
val ZhupiBgElevated: Color get() = ZhupiColors.current.bgElevated
val ZhupiBgInput: Color get() = ZhupiColors.current.bgInput
val ZhupiBgCode: Color get() = ZhupiColors.current.bgCode
val ZhupiBgTerm: Color get() = ZhupiColors.current.bgTerm
val ZhupiBorder: Color get() = ZhupiColors.current.border
val ZhupiBorderStrong: Color get() = ZhupiColors.current.borderStrong
val ZhupiText: Color get() = ZhupiColors.current.text
val ZhupiText2: Color get() = ZhupiColors.current.text2
val ZhupiText3: Color get() = ZhupiColors.current.text3
val ZhupiAccent: Color get() = ZhupiColors.current.accent
val ZhupiAccentPress: Color get() = ZhupiColors.current.accentPress
val ZhupiAccentDim: Color get() = ZhupiColors.current.accentDim
val ZhupiOnAccent: Color get() = ZhupiColors.current.onAccent
val ZhupiGreen: Color get() = ZhupiColors.current.green
val ZhupiGreenDim: Color get() = ZhupiColors.current.greenDim
val ZhupiBlue: Color get() = ZhupiColors.current.blue
val ZhupiBlueDim: Color get() = ZhupiColors.current.blueDim
val ZhupiOrange: Color get() = ZhupiColors.current.orange
val ZhupiOnOrange: Color get() = ZhupiColors.current.onOrange
val ZhupiOrangeDim: Color get() = ZhupiColors.current.orangeDim
val ZhupiRed: Color get() = ZhupiColors.current.red
val ZhupiRedDim: Color get() = ZhupiColors.current.redDim
val ZhupiAdd: Color get() = ZhupiColors.current.add
val ZhupiDel: Color get() = ZhupiColors.current.del
val ZhupiLightAccent: Color get() = ZhupiColors.current.lightAccent
val ZhupiSeal: Color get() = ZhupiColors.current.seal
val ZhupiSealPress: Color get() = ZhupiColors.current.sealPress
val ZhupiSealDim: Color get() = ZhupiColors.current.sealDim
val ZhupiOnSeal: Color get() = ZhupiColors.current.onSeal
val ZhupiCodeKeyword: Color get() = ZhupiColors.current.codeKeyword
val ZhupiCodeString: Color get() = ZhupiColors.current.codeString
val ZhupiCodeNumber: Color get() = ZhupiColors.current.codeNumber
val ZhupiCodeComment: Color get() = ZhupiColors.current.codeComment
val ZhupiTabbarBg: Color get() = ZhupiColors.current.bg
val ZhupiBadgeFg: Color get() = if (ZhupiColors.current.isDark) Color(0xFF17181A) else Color(0xFFFFFFFF)
val ZhupiOrangeBright: Color = Color(0xFFF5A623)
