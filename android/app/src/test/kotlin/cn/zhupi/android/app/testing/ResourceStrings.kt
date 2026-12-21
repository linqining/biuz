package cn.zhupi.android.app.testing

import cn.zhupi.android.app.ui.common.AppStrings
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * JVM 单测用 [AppStrings]（无 Android 资源编译产物）：直接解析仓库
 * `android/app/src/main/res/values[-en]/` 下**全部** strings 资源 XML 建 name→模板映射，
 * R.string id→name 经反射对表。中文只有 XML 一个真相源——生产改文案不需要同步改测试。
 *
 * 兼容 Android 资源语义的最小集：
 * - XML 实体（&amp; / &lt; …）由 DOM 解析自然解出；
 * - Android 反斜杠转义（\' \" \n \t \\\\）逐对手工解出；
 * - 整值双引号包裹（如 `", "` 保尾空格）由 aapt 语义剥除外层引号。
 * 格式化用 [Locale.US]（占位 %1$s / %1$d / %1$02d 与 Android Resources 同为 String.format）。
 */
object ResourceStrings {

    fun zh(): AppStrings = forDir("values")

    fun en(): AppStrings = forDir("values-en")

    /** 解析指定资源目录（zh = values / en = values-en），兼容 repo 根与 app/ 两种 workingDir。 */
    fun forDir(dir: String): AppStrings {
        val templates = loadTemplates(dir)
        val namesById = resourceNamesById()
        return AppStrings { id, args ->
            val name = namesById[id] ?: return@AppStrings id.toString()
            val template = templates[name] ?: return@AppStrings name
            if (args.isEmpty()) template else String.format(Locale.US, template, *args)
        }
    }

    private fun resourceNamesById(): Map<Int, String> =
        cn.zhupi.android.app.R.string::class.java.fields.associate { it.getInt(null) to it.name }

    private fun loadTemplates(dir: String): Map<String, String> {
        val root = sequenceOf(File("src/main/res/$dir"), File("app/src/main/res/$dir"))
            .firstOrNull { it.isDirectory }
            ?: error("找不到资源目录 src/main/res/$dir（workingDir=${File(".").absolutePath}）")
        val files = root.listFiles { f -> f.isFile && f.extension == "xml" }.orEmpty()
            .sortedBy { it.name }
        return buildMap {
            for (file in files) {
                val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                val nodes = doc.getElementsByTagName("string")
                for (i in 0 until nodes.length) {
                    val node = nodes.item(i)
                    val name = node.attributes.getNamedItem("name").nodeValue
                    put(name, androidUnescape(node.textContent))
                }
            }
        }
    }

    /** 剥外层保形引号 + 逐对解 Android 反斜杠转义。 */
    private fun androidUnescape(raw: String): String {
        var s = raw
        if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) {
            s = s.substring(1, s.length - 1)
        }
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    '\'' -> { sb.append('\''); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    else -> { sb.append(c); i += 1 }
                }
            } else {
                sb.append(c)
                i += 1
            }
        }
        return sb.toString()
    }
}
