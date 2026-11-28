package dev.privateassistant.llmeval

import dev.privateassistant.assistant.CompactEngine
import dev.privateassistant.assistant.ModelLookupAnswerer
import dev.privateassistant.assistant.ModelReplyWriter
import java.io.File

/**
 * `--print-prompts DIR`: the fixed instructions the app gives its models, each written by the app's own code (in the
 * language pack `--language` chose) to one file, byte for byte: UTF-8, no new line added. The supported way for the
 * training scripts to get them (finetune/README.md, "The prompts"), instead of reading the Kotlin sources.
 *
 * Only the instructions are files: the requests the models read with them hold data, and the generators write those
 * whole into their rows (`--reply-data`'s `prompt`, `--generate-training`'s messages). Their labels (`Question:`,
 * `Text:`, `Request:`, `Results:`, `done:`, `failed:`, `Reply:`) are the same in every language ([ModelLookupAnswerer]'s
 * and [ModelReplyWriter.Labels]).
 */
object PromptFiles {
    /** File name to text: the reply writer's, the lookup answerer's and the chat hand-over's instructions. */
    fun all(): Map<String, String> = linkedMapOf(
        "reply.system.txt" to ModelReplyWriter.SYSTEM_PROMPT,
        "lookup.system.txt" to ModelLookupAnswerer.INSTRUCTIONS,
        "chat.system.txt" to CompactEngine.CHAT_PROMPT,
    )

    /** Writes [all] into [dir] and returns the files written. */
    fun write(dir: File): List<File> {
        dir.mkdirs()
        return all().map { (name, text) -> File(dir, name).apply { writeBytes(text.toByteArray(Charsets.UTF_8)) } }
    }
}
