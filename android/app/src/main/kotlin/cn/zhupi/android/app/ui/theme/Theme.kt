package cn.zhupi.android.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 主题装配（P-003 浅色档）：
 * - 深/浅两套 [ZhupiPalette]（web 实测值，见 Color.kt）→ 组件层 `Zhupi*` 引用经 getter
 *   读当前档，切换外观即全局换肤（650 处引用点零改动）；
 * - Material 3 colorScheme 同步映射（Compose 内置组件用）；
 * - [darkTheme] 由外观偏好解析（跟随系统 / 固定浅 / 固定深），**缺省浅色**
 *   （2026-11-24 用户裁决：朱批默认浅色主题；MainActivity 显式传入偏好解析结果）。
 */

private fun schemeFor(p: ZhupiPalette, dark: Boolean) = if (dark) {
    darkColorScheme(
        // 主 강조 = 墨/纸单色系（与 iOS T.accent 一致）；朱磦仅显式用于品牌/扫码/登录/审批 CTA
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.accentDim,
        onPrimaryContainer = p.text,
        inversePrimary = p.lightAccent,
        secondary = p.text2,
        onSecondary = p.bg,
        secondaryContainer = p.border,
        onSecondaryContainer = p.text,
        // V-06「一屏一印」：Material tertiary 映射墨/纸次级中性色，避免内置组件误刷朱砂红，同时杜绝旧紫色残留
        tertiary = p.text2,
        onTertiary = p.bg,
        tertiaryContainer = p.bgInput,
        onTertiaryContainer = p.text,
        background = p.bg,
        onBackground = p.text,
        surface = p.bgCard,
        onSurface = p.text,
        surfaceVariant = p.bgInput,
        onSurfaceVariant = p.text2,
        surfaceDim = p.bg,
        surfaceBright = p.bgElevated,
        // 「背景 → 卡片 → 浮层」三级递亮分层
        surfaceContainerLowest = p.bgCode,
        surfaceContainerLow = p.bgCard,
        surfaceContainer = p.bgCard,
        surfaceContainerHigh = p.bgElevated,
        surfaceContainerHighest = p.bgInput,
        outline = p.border,
        outlineVariant = p.borderStrong,
        error = p.red,
        onError = Color(0xFF2B0808),
        errorContainer = p.redDim,
        onErrorContainer = Color(0xFFFF8A8A),
        inverseSurface = p.text,
        inverseOnSurface = p.bg,
        scrim = Color(0xFF000000),
    )
} else {
    lightColorScheme(
        // 主强调 = 墨/纸单色系（与 iOS T.accent 一致）；朱磦仅显式用于品牌/扫码/登录/审批 CTA
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.accentDim,
        onPrimaryContainer = p.text,
        inversePrimary = p.lightAccent,
        secondary = p.text2,
        onSecondary = p.bg,
        secondaryContainer = p.border,
        onSecondaryContainer = p.text,
        // V-06「一屏一印」：Material tertiary 映射墨/纸次级中性色，避免内置组件误刷朱砂红
        tertiary = p.text2,
        onTertiary = p.bg,
        tertiaryContainer = p.bgInput,
        onTertiaryContainer = p.text,
        background = p.bg,
        onBackground = p.text,
        surface = p.bgCard,
        onSurface = p.text,
        surfaceVariant = p.bgInput,
        onSurfaceVariant = p.text2,
        surfaceDim = p.bg,
        surfaceBright = p.bgCard,
        surfaceContainerLowest = p.bgCard,
        surfaceContainerLow = p.bgCard,
        surfaceContainer = p.bgCard,
        surfaceContainerHigh = p.bgCode,
        surfaceContainerHighest = p.bgInput,
        outline = p.border,
        outlineVariant = p.borderStrong,
        error = p.red,
        onError = Color(0xFFFFFFFF),
        errorContainer = p.redDim,
        onErrorContainer = Color(0xFF7F1D1D),
        inverseSurface = p.text,
        inverseOnSurface = p.bgCard,
        scrim = Color(0xFF000000),
    )
}

@Composable
fun ZhupiTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit,
) {
    // V-12：响应式 mutableStateOf + LocalZhupiPalette，深浅档切换立即触发全树重组
    val palette = if (darkTheme) ZhupiDarkPalette else ZhupiLightPalette
    ZhupiColors.current = palette
    androidx.compose.runtime.CompositionLocalProvider(
        LocalZhupiPalette provides palette,
    ) {
        MaterialTheme(
            colorScheme = schemeFor(palette, darkTheme),
            typography = ZhupiTypography,
            content = content,
        )
    }
}
