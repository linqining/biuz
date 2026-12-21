package cn.zhupi.android.app.ui.theme

// 排版阶守卫（2026-11-24 UIUX 审查 C 批次）。
//
// 修复前的量化事实：全仓 504 处硬编码 `fontSize`、20 种字号，其中 6 个 x.5 半档共 108 处
// （9.5/10.5/11.5/12.5/13.5/14.5/15.5）——差 0.5sp 在 400+ ppi 屏肉眼不可辨，却多出 6 个样式。
//
// 本测试直接扫源码，任何**半档**回流即失败（含 `.5` 形式）。
// 为什么不在此断言「只有 8 档」：字形尺寸（emoji/箭头/图标字符）本就不属排版阶，
// 见 Type.kt 的 ZhupiGlyph；用正则只挡半档是最稳且无误伤的口径。
//
// 目录约定：Gradle 单测的工作目录是模块目录（android/app），故源码根为 src/main/kotlin。
// 目录缺失时跳过（不误报）——CI/其它工作目录下调用的场景。

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TypographyScaleGuardTest {

    companion object {
        /**
         * V-11 补强：拦截裸写与括号包裹的 x.5 半档字号，例如 `14.5.sp`、`14.5f.sp`、
         * `(14.5f).sp`、`(14.5).sp` 以及 `(if (...) 18f else 14.5f).sp`。
         */
        val HALF_STEP_FONT_SIZE_REGEX = Regex(
            """\b\d+\.5f?\s*\)?\.sp\b|fontSize\s*=\s*\([^)]*\b\d+\.5f?\b[^)]*\)\.sp""",
        )

        /** 合法字号档位 = 文本 8 档 {10,11,12,13,14,15,17,22} ∪ 字形阶 {10,16,20,26}。 */
        val ALLOWED_FONT_SIZES = setOf("10", "11", "12", "13", "14", "15", "16", "17", "20", "22", "26")

        private val DIRECT_FONT_SIZE_REGEX = Regex("""fontSize\s*=\s*\(?\s*([0-9]+(?:\.[0-9]+)?)f?\s*\)?\.sp""")
        private val PAREN_EXPR_FONT_SIZE_REGEX = Regex("""fontSize\s*=\s*\(([^)]+)\)\.sp""")
        private val STANDALONE_PAREN_SP_REGEX = Regex("""\(\s*([0-9]+(?:\.[0-9]+)?)f?\s*\)\.sp""")
        private val FLOAT_OR_BRANCH_LITERAL_REGEX = Regex(
            """(?:then|else|\?|:)\s*([0-9]+(?:\.[0-9]+)?)f?\b|\b([0-9]+(?:\.[0-9]+)?)f\b""",
        )

        /** 提取单行代码中的所有字面量字号（含 `(14.5f).sp` / `(18).sp` / 条件括号表达式）。 */
        fun extractFontSizeValues(line: String): List<String> {
            val trimmed = line.trimStart()
            if (trimmed.startsWith("//") || trimmed.startsWith("*")) return emptyList()
            val found = ArrayList<String>()
            DIRECT_FONT_SIZE_REGEX.findAll(line).forEach { m ->
                found.add(m.groupValues[1])
            }
            STANDALONE_PAREN_SP_REGEX.findAll(line).forEach { m ->
                val v = m.groupValues[1]
                if (v !in found) found.add(v)
            }
            PAREN_EXPR_FONT_SIZE_REGEX.findAll(line).forEach { m ->
                val inner = m.groupValues[1]
                FLOAT_OR_BRANCH_LITERAL_REGEX.findAll(inner).forEach { lit ->
                    val v = lit.groupValues[1].ifEmpty { lit.groupValues[2] }
                    if (v.isNotEmpty() && v !in found) found.add(v)
                }
            }
            return found
        }
    }

    private fun sourceRoot(): File? {
        val candidates = listOf(
            File("src/main/kotlin"),                 // android/app（常规）
            File("app/src/main/kotlin"),             // android/（仓库根启动）
            File("android/app/src/main/kotlin"),     // 仓库根
        )
        return candidates.firstOrNull { it.isDirectory }
    }

    @Test
    fun noHalfStepFontSizes() {
        val root = sourceRoot()
        if (root == null) {
            println("TypographyScaleGuardTest: 源码目录不在预期位置，跳过（非失败）")
            return
        }
        val offenders = ArrayList<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            f.readLines().forEachIndexed { i, line ->
                val trimmed = line.trimStart()
                if (!trimmed.startsWith("//") && !trimmed.startsWith("*") &&
                    HALF_STEP_FONT_SIZE_REGEX.containsMatchIn(line)
                ) {
                    offenders.add("${f.path}:${i + 1}: ${line.trim()}")
                }
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "文本字号只允许整数档（见 Type.kt ZhupiFont）；x.5 半档会制造无系统的样式：\n" +
                offenders.joinToString("\n"),
        )
    }

    @Test
    fun fontTokenScaleIsAscendingAndSmall() {
        val steps = listOf(
            ZhupiFont.mono, ZhupiFont.micro, ZhupiFont.caption,
            ZhupiFont.bodyCompact, ZhupiFont.body, ZhupiFont.subtitle,
            ZhupiFont.title, ZhupiFont.display,
        )
        assertTrue(steps == steps.sorted(), "文本档位必须递增：$steps")
        assertTrue(steps.size <= 8, "文本档位不得超过 8 档（超过说明又在随手加字号）：$steps")
        assertTrue(steps.distinct().size == steps.size, "档位不得重复：$steps")
    }

    @Test
    fun noBareAlphaMagicNumbers() {
        val root = sourceRoot() ?: run {
            println("TypographyScaleGuardTest: 源码目录不在预期位置，跳过（非失败）")
            return
        }
        // 修饰色透明度只允许 5 档语义值（ZhupiAlpha）；裸写 0.37f 之类即失败。
        // 例外：Color.Transparent / alpha = 1f / 0f 的完全透明/不透明不在此列。
        // （2026-12-20 走查 D30-A 首版被本门误伤：渐隐末端的 `copy(alpha = 0f)` 是色相保持的
        // 全透明端点、不是修饰色档位——上一行例外此前只写在注释里，正则未落实；负向前瞻
        // 排除 0f/1f 字面量，其余数值照旧全拦。）
        val bare = Regex(
            """copy\(\s*alpha\s*=\s*(?!(?:0|1|0\.0+|1\.0+)f?\s*\))[0-9]+\.?[0-9]*f?\s*\)""",
        )
        val offenders = ArrayList<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            f.readLines().forEachIndexed { i, line ->
                if (bare.containsMatchIn(line)) offenders.add("${f.path}:${i + 1}: ${line.trim()}")
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "修饰色透明度只允许 ZhupiAlpha 的 5 档（faint/subtle/half/dense/nearSolid）：\n" +
                offenders.joinToString("\n"),
        )
    }

    @Test
    fun noBarePaddingLiterals() {
        val root = sourceRoot() ?: run {
            println("TypographyScaleGuardTest: 源码目录不在预期位置，跳过（非失败）")
            return
        }
        // padding 只允许 ZhupiSpacing 令牌（8 节奏档 + 2 布局偏移档）。
        // 例外：Modifier.padding 的 PaddingValues(...) 形式不在本正则内（另算）。
        val bare = Regex("""\.padding\([^()]*?[0-9]+\.dp[^()]*?\)""")
        val offenders = ArrayList<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            f.readLines().forEachIndexed { i, line ->
                if (bare.containsMatchIn(line)) offenders.add("${f.path}:${i + 1}: ${line.trim()}")
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "padding 只允许 ZhupiSpacing 令牌（禁裸 dp 字面量）：\n" + offenders.joinToString("\n"),
        )
    }

    @Test
    fun spacingScaleIsAscendingWithTwoOffsetTiers() {
        val rhythm = listOf(
            ZhupiSpacing.xxs, ZhupiSpacing.xs, ZhupiSpacing.tiny, ZhupiSpacing.sm,
            ZhupiSpacing.md, ZhupiSpacing.lg, ZhupiSpacing.xl, ZhupiSpacing.xxl,
        )
        assertTrue(rhythm == rhythm.sorted(), "节奏档必须递增：$rhythm")
        assertEquals(8, rhythm.distinct().size, "节奏档恒 8 档：$rhythm")
        // 布局偏移档独立于节奏档（保值，不参与 2 的幂收敛）
        assertTrue(ZhupiSpacing.offsetLg > ZhupiSpacing.xxl, "偏移档必须大于最大节奏档")
        assertTrue(ZhupiSpacing.offsetXl > ZhupiSpacing.offsetLg)
    }

    @Test
    fun alphaScaleHasFiveSemanticLevels() {
        val levels = listOf(
            ZhupiAlpha.faint, ZhupiAlpha.subtle, ZhupiAlpha.half,
            ZhupiAlpha.dense, ZhupiAlpha.nearSolid,
        )
        assertTrue(levels == levels.sorted(), "alpha 档位必须递增：$levels")
        assertEquals(5, levels.distinct().size, "语义 alpha 恒 5 档：$levels")
    }

    @Test
    fun glyphScaleIsSeparateFromTextScale() {
        // 字形阶不受 8 档限制，但必须与文本阶分开命名空间（防止有人把 26sp 图标并进标题档）
        assertTrue(ZhupiGlyph.lg > ZhupiFont.display, "空态图标（26）应大于页面标题（22）")
        assertTrue(ZhupiGlyph.lg !in listOf(ZhupiFont.display, ZhupiFont.title))
    }

    @Test
    fun noDimAlphaOverrides() {
        val root = sourceRoot() ?: run {
            println("TypographyScaleGuardTest: 源码目录不在预期位置，跳过（非失败）")
            return
        }
        // dim 色（*Dim，自带 ~10% alpha）**不得**用 .copy(alpha = ZhupiAlpha.x) 覆写：
        // Compose 的 copy(alpha=) 是赋值不是相乘，10% 会被直接改写成 50% —— 色块浓 5~10 倍。
        // iOS 那边的 .opacity(x) 是相乘语义，逐字直译过来必踩（2026-11-24 实证 4 处：
        // 后台任务行/工作流执行者行/子代理行/面板胶囊选中态，其中胶囊对比度掉到 1.9:1）。
        // 正确写法：dim.copy(alpha = dim.alpha * ZhupiAlpha.x)
        val bad = Regex("""Dim\.copy\(\s*alpha\s*=\s*ZhupiAlpha\.""")
        val offenders = ArrayList<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            f.readLines().forEachIndexed { i, line ->
                if (bad.containsMatchIn(line)) offenders.add("${f.path}:${i + 1}: ${line.trim()}")
            }
        }
        assertTrue(
            offenders.isEmpty(),
            "dim 色 alpha 必须相乘（dim.copy(alpha = dim.alpha * ZhupiAlpha.x)），不能赋值：\n" +
                offenders.joinToString("\n"),
        )
    }

    @Test
    fun fontSizesStayOnScale() {
        val root = sourceRoot() ?: run {
            println("TypographyScaleGuardTest: 源码目录不在预期位置，跳过（非失败）")
            return
        }
        // 合法档位 = 文本 8 档 {10,11,12,13,14,15,17,22} ∪ 字形阶 {10,16,20,26}。
        // 例外：SealStamp 的印面字 30sp（品牌资产，不属排版阶，见 brand/seal/motion-spec）。
        // 2026-11-24 收口时清掉的档外值：7 / 8 / 9 / 18 / 24（共 14 处）。
        val bad = ArrayList<String>()
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val isStamp = f.name == "SealStamp.kt"
            f.readLines().forEachIndexed { i, line ->
                extractFontSizeValues(line).forEach { v ->
                    val ok = v in ALLOWED_FONT_SIZES || (isStamp && v == "30")
                    if (!ok) bad.add("${f.path}:${i + 1}: ${line.trim()} (value=$v)")
                }
            }
        }
        assertTrue(
            bad.isEmpty(),
            "字号必须在档（文本 10/11/12/13/14/15/17/22，字形 10/16/20/26）：\n" +
                bad.joinToString("\n"),
        )
    }
}
