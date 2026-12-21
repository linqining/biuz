package cn.zhupi.android.app.testing

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 全资源目录 zh/en 键集对账（UI 走查修复轮 2026-12-20 新增三张域表 strings_walk_{chat,list,nonui}
 * 之后，主表对账 `Phase1UxParityTest` 只覆盖 values/strings.xml——这里按**目录内全部 strings
 * 资源 XML 的键并集**对账，并禁止同目录内跨文件重名（aapt 对重名直接构建失败，但报错点
 * 离责任人很远）。
 */
class StringCatalogParityTest {

    private fun resourceDir(dir: String): File =
        sequenceOf(File("src/main/res/$dir"), File("app/src/main/res/$dir"))
            .firstOrNull { it.isDirectory }
            ?: error("找不到资源目录 src/main/res/$dir（workingDir=${File(".").absolutePath}）")

    private fun keysByFile(dir: String): Map<String, List<String>> {
        val files = resourceDir(dir).listFiles { f -> f.isFile && f.extension == "xml" }.orEmpty().sortedBy { it.name }
        val factory = DocumentBuilderFactory.newInstance()
        return files.associate { file ->
            val doc = factory.newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("string")
            file.name to buildList { for (i in 0 until nodes.length) add(nodes.item(i).attributes.getNamedItem("name").nodeValue) }
        }
    }

    /** `<plurals>`：name → quantity 集合（UI 走查修复轮 E12：计数文案单复数，en 走 one/other）。 */
    private fun pluralsByDir(dir: String): Map<String, Set<String>> {
        val files = resourceDir(dir).listFiles { f -> f.isFile && f.extension == "xml" }.orEmpty().sortedBy { it.name }
        val factory = DocumentBuilderFactory.newInstance()
        val out = mutableMapOf<String, Set<String>>()
        for (file in files) {
            val doc = factory.newDocumentBuilder().parse(file)
            val nodes = doc.getElementsByTagName("plurals")
            for (i in 0 until nodes.length) {
                val node = nodes.item(i)
                val name = node.attributes.getNamedItem("name").nodeValue
                val quantities = node.childNodes.let { children ->
                    buildSet { for (j in 0 until children.length) {
                        val child = children.item(j)
                        if (child.nodeType == org.w3c.dom.Node.ELEMENT_NODE) add(child.attributes.getNamedItem("quantity").nodeValue)
                    } }
                }
                val previous = out.putIfAbsent(name, quantities)
                assertTrue(previous == null, "$dir 内重名 plurals $name")
            }
        }
        return out
    }

    @Test
    fun pluralsAreMirroredAcrossLocalesAndEnglishDeclaresOneAndOther() {
        val zh = pluralsByDir("values")
        val en = pluralsByDir("values-en")
        assertTrue(zh.size >= 21, "plurals 数量异常：${zh.size}")
        assertEquals(zh.keys, en.keys, "plurals zh/en 名称集不一致：zh-only=${zh.keys - en.keys} en-only=${en.keys - zh.keys}")
        for ((name, quantities) in en) {
            assertTrue(quantities.containsAll(listOf("one", "other")), "$name en 缺 one/other：$quantities")
        }
        for ((name, quantities) in zh) {
            assertTrue("one" !in quantities, "$name zh 不应声明 one（中文无单复数类别，只会落到 other）：$quantities")
        }
    }

    @Test
    fun noKeyIsDefinedTwiceWithinADirectory() {
        for (dir in listOf("values", "values-en")) {
            val seen = mutableMapOf<String, String>()
            for ((file, keys) in keysByFile(dir)) {
                for (key in keys) {
                    val previous = seen.putIfAbsent(key, file)
                    assertTrue(previous == null, "$dir 内重名键 $key：$previous 与 $file")
                }
            }
        }
    }

    @Test
    fun zhAndEnDirectoriesExposeIdenticalKeySets() {
        val zh = keysByFile("values").values.flatten().toSet()
        val en = keysByFile("values-en").values.flatten().toSet()
        assertTrue(zh.size > 1000, "zh 目录读到的键数异常：${zh.size}")
        assertEquals(zh, en, "zh/en 键集不一致：zh-only=${zh - en} en-only=${en - zh}")
    }
}
