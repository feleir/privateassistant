package dev.privateassistant.llmeval

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `--print-prompts` writes the app's instructions byte for byte: the same bytes as the golden copies the assistant's
 * PromptsGoldenTest holds, which the talker was trained on. A training script that reads these files gets exactly the
 * app's text.
 */
class PromptFilesTest {
    private val goldens = File("../assistant/src/test/resources/prompts")

    @Test
    fun theFilesAreTheGoldenPrompts() {
        val dir = Files.createTempDirectory("prompts").toFile()
        try {
            val written = PromptFiles.write(dir).associate { it.name to it.readBytes() }
            val golden = mapOf("reply.system.txt" to "reply-system.txt", "lookup.system.txt" to "lookup-system.txt", "chat.system.txt" to "command-chat.txt")
            assertEquals(golden.keys, written.keys)
            for ((name, goldenName) in golden) {
                assertEquals(File(goldens, goldenName).readText(Charsets.UTF_8), written.getValue(name).toString(Charsets.UTF_8), name)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
