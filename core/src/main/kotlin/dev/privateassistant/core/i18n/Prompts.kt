package dev.privateassistant.core.i18n

import java.util.concurrent.ConcurrentHashMap

/**
 * The parts of the models' prompts that a language translates: a pack's `lang/<tag>/prompts.properties`
 * ([PackFile.PROMPTS]), parsed by [ReplyFormat] like the replies (docs/ADDING-A-LANGUAGE.md §2.1, `prompts.properties`).
 *
 * The models were trained on these exact texts (FunctionGemma on the command prompts, the talker on the reply and lookup
 * ones), so English's must not change without a training round; `PromptsGoldenTest` (assistant) holds every rendered
 * prompt byte for byte. A new language's models are trained on its own pack's texts.
 *
 * What is *not* here, and the same for every language, are the labels the code writes and reads back and the models
 * learned as structure: the short prompt's first line and name labels (`CompactFormat`), the talker's `Request:`,
 * `Results:`, `done:`, `failed:`, `Reply:` (`ModelReplyWriter`) and `Question:`, `Text:` (`ModelLookupAnswerer`).
 *
 * A prompt a pack lacks is written in the default pack's words, as a reply is.
 */
class Prompts private constructor(
    val pack: LanguagePack,
    private val messages: Map<String, ReplyFormat.Message>,
    private val fallback: Prompts?,
) {
    private val plural: PluralRules.Rule = PluralRules.of(pack.locale.language)
        ?: throw IllegalArgumentException("${pack.tag}: no plural rule for \"${pack.locale.language}\"; add one to PluralRules")

    /** The keys this pack's file has. */
    val keys: Set<String> get() = messages.keys

    /** This pack's own prompt for [key], parsed; null when its file does not have it. */
    fun message(key: String): ReplyFormat.Message? = messages[key]

    /** The prompt for [key] with [args] in place; throws when no pack has the key, a bug the tests catch. */
    fun format(key: String, args: Map<String, Any?> = emptyMap()): String =
        messages[key]?.format(args, plural) ?: fallback?.format(key, args)
            ?: throw IllegalArgumentException("No prompt \"$key\" in ${pack.folder}/${PackFile.PROMPTS.fileName}")

    // --- FunctionGemma's prompt and a general model's (Assistant, LlmPrompt, CompactEngine).

    /** `Assistant.systemPrompt`'s instructions, before the home's names (which a general model reads; FunctionGemma does not). */
    fun commandSystem(): String = format(COMMAND_SYSTEM)

    /** The request's time line: [time] written with [commandTimePattern]. */
    fun commandTime(time: String): String = format(COMMAND_TIME, mapOf("time" to time))

    /** The `java.time` pattern of the time line's date and time, in the pack's locale. */
    fun commandTimePattern(): String = format(COMMAND_TIME_PATTERN)

    /** The first line of the earlier exchanges in a request (`LlmPrompt.firstTurn`). */
    fun commandEarlier(): String = format(COMMAND_EARLIER)

    /** One earlier request, as the user said it. */
    fun commandUser(text: String): String = format(COMMAND_USER, mapOf("text" to text))

    /** One earlier answer, as the assistant said it. */
    fun commandYou(text: String): String = format(COMMAND_YOU, mapOf("text" to text))

    /** The request itself, after the time line or the earlier exchanges. */
    fun commandRequest(text: String): String = format(COMMAND_REQUEST, mapOf("text" to text))

    /** What the model reads in the history instead of a tool's outside text; [tools] are the tools' names. */
    fun commandReadOutResult(tools: String): String = format(COMMAND_READ_OUT_RESULT, mapOf("tools" to tools))

    /** What the model reads in the history instead of a looked-up answer. */
    fun commandReadOutLookup(): String = format(COMMAND_READ_OUT_LOOKUP)

    /** A chat model's instructions for a `chat` hand-over (`CompactEngine`; llmeval's `--chat-model`). */
    fun chatSystem(): String = format(CHAT_SYSTEM)

    // --- The talker (ModelReplyWriter, ModelLookupAnswerer).

    /** The reply writer's instructions and examples; the examples use the fixed labels `ModelReplyWriter.render` writes. */
    fun replySystem(): String = format(REPLY_SYSTEM)

    /** The reply writer's one-request prompt with no examples: what the user said ([request]) and the tools' [report]. */
    fun replyPlain(request: String, report: String): String = format(REPLY_PLAIN, mapOf("request" to request, "report" to report))

    /** The lookup answerer's instructions; [decline] is the one sentence taken as "the text does not answer". */
    fun lookupSystem(decline: String): String = format(LOOKUP_SYSTEM, mapOf("decline" to decline))

    override fun toString(): String = "Prompts(${pack.tag})"

    companion object {
        const val COMMAND_SYSTEM = "command.system"
        const val COMMAND_TIME = "command.time"
        const val COMMAND_TIME_PATTERN = "command.time_pattern"
        const val COMMAND_EARLIER = "command.earlier"
        const val COMMAND_USER = "command.user"
        const val COMMAND_YOU = "command.you"
        const val COMMAND_REQUEST = "command.request"
        const val COMMAND_READ_OUT_RESULT = "command.read_out_result"
        const val COMMAND_READ_OUT_LOOKUP = "command.read_out_lookup"
        const val CHAT_SYSTEM = "chat.system"
        const val REPLY_SYSTEM = "reply.system"
        const val REPLY_PLAIN = "reply.plain"
        const val LOOKUP_SYSTEM = "lookup.system"

        /** Every key a pack has, with its placeholders: what the code passes (`PromptsTest` and `LanguagePackTest` check both). */
        val KEYS: Map<String, Set<String>> = mapOf(
            COMMAND_SYSTEM to emptySet(),
            COMMAND_TIME to setOf("time"),
            COMMAND_TIME_PATTERN to emptySet(),
            COMMAND_EARLIER to emptySet(),
            COMMAND_USER to setOf("text"),
            COMMAND_YOU to setOf("text"),
            COMMAND_REQUEST to setOf("text"),
            COMMAND_READ_OUT_RESULT to setOf("tools"),
            COMMAND_READ_OUT_LOOKUP to emptySet(),
            CHAT_SYSTEM to emptySet(),
            REPLY_SYSTEM to emptySet(),
            REPLY_PLAIN to setOf("request", "report"),
            LOOKUP_SYSTEM to setOf("decline"),
        )

        private val loaded = ConcurrentHashMap<String, Prompts>()

        /** English, the default pack's prompts. */
        val DEFAULT: Prompts by lazy { load(Languages.DEFAULT) }

        /** The prompts of the household's language ([Languages.current]): English until it is chosen, and in tests. */
        val current: Prompts get() = of(Languages.current)

        /** A registered pack's prompts, read once. */
        fun of(pack: LanguagePack): Prompts =
            if (pack.tag == Languages.DEFAULT.tag) DEFAULT else loaded.getOrPut(pack.tag) { load(pack) }

        /** Reads and parses [pack]'s prompts; throws [ReplyFormatException] naming the key of one that does not parse. */
        fun load(pack: LanguagePack): Prompts {
            val entries = pack.properties(PackFile.PROMPTS).orEmpty()
            val messages = entries.toSortedMap().mapValues { (key, text) ->
                try {
                    ReplyFormat.parse(text)
                } catch (e: ReplyFormatException) {
                    throw ReplyFormatException("${pack.folder}/${PackFile.PROMPTS.fileName}, $key: ${e.message}")
                }
            }
            return Prompts(pack, messages, if (pack.tag == Languages.DEFAULT_TAG) null else DEFAULT)
        }
    }
}
