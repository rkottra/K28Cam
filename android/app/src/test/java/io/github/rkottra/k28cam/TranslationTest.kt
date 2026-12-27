package io.github.rkottra.k28cam

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class TranslationTest {
    private val placeholder = Regex("""%\d\$[sd]""")

    private fun strings(folder: String): Map<String, String> {
        val files = File("src/main/res/$folder").listFiles().orEmpty().filter { it.name.startsWith("strings") }
        return files.flatMap { file ->
            val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as Element }
        }
            .filter { it.getAttribute("translatable") != "false" }
            .associate { it.getAttribute("name") to it.textContent }
    }

    @Test
    fun hungarianIsComplete() = assertEquals(strings("values").keys, strings("values-hu").keys)

    /** Más nyelv lehet hiányos, de a behelyettesített részek ott sem térhetnek el. */
    @Test
    fun placeholdersMatchInEveryLanguage() {
        val english = strings("values")
        File("src/main/res").list().orEmpty().filter { it.matches(Regex("values-[a-z]{2}")) }.forEach { folder ->
            strings(folder).forEach { (name, text) ->
                assertEquals(
                    "$folder/$name",
                    placeholder.findAll(english.getValue(name)).map { it.value }.toSet(),
                    placeholder.findAll(text).map { it.value }.toSet(),
                )
            }
        }
    }
}
