package cn.zhupi.android.app.ui.theme

// 动效令牌 + 印系色令牌回归门（2026-11-24 UIUX 审查报告 A/B 批次）。
//
// 两条纪律不能靠肉眼守：
// 1) 落印五个时长必须与 brand/seal/motion-spec.html 逐字一致——改了就是偏离品牌；
// 2) 调色板不得再出现品牌四色之外的「标识色」——violet 曾以 #7C3AED/#C792FF 藏在
//    调色板和 Material3 tertiary 里（审查报告 P0-②），删掉后必须有测试挡住回归。

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MotionAndPaletteTest {

    @Test
    fun stampDurationsMatchMotionSpecVerbatim() {
        // brand/seal/motion-spec.html：落印 460ms · 停驻 700ms · 离场 180ms ·
        // 印泥外溢 520ms（延迟 180ms）
        assertEquals(460, ZhupiMotion.stamp, "落印总时长")
        assertEquals(700, ZhupiMotion.stampHold, "停驻")
        assertEquals(180, ZhupiMotion.stampExit, "离场")
        assertEquals(520, ZhupiMotion.ring, "印泥外溢")
        assertEquals(180L, ZhupiMotion.ringDelay, "外溢延迟")
    }

    @Test
    fun pressDurationsAreShorterThanStamp() {
        // 按钮按压是从落印语言派生的**收窄**版：不做过冲、时长远短于落印，
        // 否则「过冲」这个签名会被每个按钮稀释掉（报告 §4.3）
        assertTrue(ZhupiMotion.pressIn < ZhupiMotion.stamp, "按下必须比落印短")
        assertTrue(ZhupiMotion.pressOut < ZhupiMotion.stamp, "回弹必须比落印短")
        assertTrue(ZhupiMotion.pressIn < ZhupiMotion.pressOut, "压下比回弹快（压实手感）")
        assertEquals(0.96f, ZhupiMotion.pressedScale, "按压缩放 0.96（再小像按坏）")
    }

    @Test
    fun brandColorsAreExactlyTheFourSealTokens() {
        // 品牌四色（brand/seal/README.md:39）
        assertEquals(Color(0xFFD2402E), ZhupiLightPalette.seal, "朱磦")
        assertEquals(Color(0xFF17181A), ZhupiLightPalette.text, "墨")
        // 纸：锁品牌档 brand/seal/README.md:39 的值。沿革：#F7F3EC → 2026-11-24 加深
        // #F2EADB（Android 三报「不是纸色」，当时加过「离纯白 ≥30 阶」硬门）→ 2026-11-25
        // 用户看 iOS 实机报「太深」裁定回退 #F7F3EC，品牌档同步回写——≥30 阶门随裁决撤销
        // （用户明知该值偏浅仍选择它；「读作白」再报时走卡面描边另案，不再动纸基值）。
        assertEquals(Color(0xFFF7F3EC), ZhupiLightPalette.bg, "纸（2026-11-25 回退品牌原值）")
        assertEquals(Color(0x2417181A), ZhupiLightPalette.border, "浅档纸卡描边应为 14% 墨")
        // 钤灰没有独立令牌位（由 text2/text3 的墨/纸 alpha 承载），此处只锁前三色
    }

    @Test
    fun sealStaysVermilionInBothTiers() {
        // violet 字段已从调色板删除（编译期不可能再引用）；这里锁运行时值：
        // 两档的 seal 都必须是朱磦系，不能回退成紫。
        assertEquals(Color(0xFFD2402E), ZhupiDarkPalette.seal)
        assertEquals(Color(0xFFB03020), ZhupiDarkPalette.sealPress)
    }

    @Test
    fun materialPrimaryMapsToAccentWhileBrandSealIsDedicated() {
        // 与 iOS Theme.swift .tint(T.accent) 对齐：Material primary 映射墨/纸中性强调（p.accent），
        // 朱磦（ZhupiSeal）仅显式用于品牌/扫码/登录/审批 CTA，避免全仓开关、进度条、按钮误染红。
        val theme = listOf(
            java.io.File("src/main/kotlin/cn/zhupi/android/app/ui/theme/Theme.kt"),
            java.io.File("app/src/main/kotlin/cn/zhupi/android/app/ui/theme/Theme.kt"),
            java.io.File("android/app/src/main/kotlin/cn/zhupi/android/app/ui/theme/Theme.kt"),
        ).firstOrNull { it.isFile } ?: run {
            println("MotionAndPaletteTest: Theme.kt 不在预期位置，跳过（非失败）")
            return
        }
        val src = theme.readText()
        assertEquals(
            2,
            Regex("""primary = p\.accent,""").findAll(src).count(),
            "深浅两档的 Material primary 都必须映射到 accent（与 iOS .tint(T.accent) 对齐）：\n$src".take(400),
        )
        assertEquals(
            2,
            Regex("""onPrimary = p\.onAccent,""").findAll(src).count(),
            "onPrimary 必须成对映射到 onAccent",
        )
    }

    @Test
    fun codeSyntaxHighlightTokensMeetWcagContrastInBothTiers() {
        fun channelLum(c: Float): Double =
            if (c <= 0.04045f) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
        fun luminance(color: Color): Double =
            0.2126 * channelLum(color.red) +
                0.7152 * channelLum(color.green) +
                0.0722 * channelLum(color.blue)
        fun contrast(fg: Color, bg: Color): Double {
            val l1 = maxOf(luminance(fg), luminance(bg))
            val l2 = minOf(luminance(fg), luminance(bg))
            return (l1 + 0.05) / (l2 + 0.05)
        }
        listOf("dark" to ZhupiDarkPalette, "light" to ZhupiLightPalette).forEach { (tier, p) ->
            listOf(
                "codeKeyword" to p.codeKeyword,
                "codeString" to p.codeString,
                "codeNumber" to p.codeNumber,
                "codeComment" to p.codeComment,
            ).forEach { (name, fg) ->
                val ratio = contrast(fg, p.bgCode)
                assertTrue(
                    ratio >= 4.5,
                    "$tier.$name 在 bgCode 上对比度仅 ${"%.2f".format(ratio)}:1（须 ≥4.5:1）",
                )
            }
        }
    }
}
