package dev.privateassistant.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text the household reads never points at the developers' documents ("see docs/SPEECH.md"). */
class NoDocPathsInTextTest {
    private val docPath = Regex("""docs/|\b[A-Z][A-Z0-9-]+\.md\b|\.md\b""")

    @Test
    fun noStringResourceMentionsADocument() {
        val dir = sequenceOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val found = dir.walkTopDown()
            .filter { it.isFile && it.extension == "xml" && it.parentFile.name.startsWith("values") }
            .flatMap { file ->
                val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
                sequenceOf("string", "item").flatMap { tag ->
                    val nodes = doc.getElementsByTagName(tag)
                    (0 until nodes.length).asSequence().map { nodes.item(it) }
                }.filter { docPath.containsMatchIn(it.textContent) }
                    .map { "${file.name}: ${it.attributes?.getNamedItem("name")?.nodeValue ?: it.parentNode.attributes?.getNamedItem("name")?.nodeValue}" }
            }.toList()
        assertTrue("on-screen text mentions a document: $found", found.isEmpty())
    }

    @Test
    fun noSpokenReplyMentionsADocument() {
        val file = sequenceOf(
            File("../core/src/main/resources/lang/en/replies.properties"),
            File("core/src/main/resources/lang/en/replies.properties"),
        ).first { it.isFile }
        val found = file.readLines().filter { !it.trimStart().startsWith("#") && docPath.containsMatchIn(it.substringAfter('=', "")) }
        assertTrue("a spoken reply mentions a document: $found", found.isEmpty())
    }
}
