package dev.privateassistant.core.i18n

import java.util.concurrent.ConcurrentHashMap

/**
 * Every sentence the tools and the assistant say, in one language: a pack's `lang/<tag>/replies.properties`
 * ([PackFile.REPLIES]), parsed by [ReplyFormat] (docs/ADDING-A-LANGUAGE.md §2.1, `replies.properties`). Code says a reply through its typed key in
 * [Say] (`Say.Lights.notFound(name)`), which formats it with [current].
 *
 * A reply a pack lacks is said in the default pack's words (English), so a half-done translation never leaves the
 * tablet silent; `LanguagePackTest` makes sure a registered pack lacks none.
 */
class Replies private constructor(
    val pack: LanguagePack,
    private val messages: Map<String, ReplyFormat.Message>,
    private val fallback: Replies?,
) {
    /** The pack's plural rule, which `{n, plural, …}` picks its branch by. */
    val plural: PluralRules.Rule = PluralRules.of(pack.locale.language)
        ?: throw IllegalArgumentException("${pack.tag}: no plural rule for \"${pack.locale.language}\"; add one to PluralRules")

    /** The keys this pack's file has. */
    val keys: Set<String> get() = messages.keys

    /** This pack's own reply for [key], parsed; null when its file does not have it. */
    fun message(key: String): ReplyFormat.Message? = messages[key]

    /** Whether [key] can be said: this pack has it, or the default pack does. */
    fun has(key: String): Boolean = key in messages || fallback?.has(key) == true

    /** The reply for [key] with [args] in place; throws when no pack has the key, a bug the tests catch. */
    fun format(key: String, args: Map<String, Any?> = emptyMap()): String =
        formatOrNull(key, args) ?: throw IllegalArgumentException("No reply \"$key\" in ${pack.folder}/${PackFile.REPLIES.fileName}")

    /** Like [format], but null when no pack has [key] (a family's reply that a table entry does not have). */
    fun formatOrNull(key: String, args: Map<String, Any?> = emptyMap()): String? =
        messages[key]?.format(args, plural) ?: fallback?.formatOrNull(key, args)

    override fun toString(): String = "Replies(${pack.tag})"

    companion object {
        private val loaded = ConcurrentHashMap<String, Replies>()

        /** English, the default pack's replies. */
        val DEFAULT: Replies by lazy { load(Languages.DEFAULT) }

        @Volatile private var chosen: Replies? = null

        /**
         * The replies the tablet speaks: those of the household's language, chosen once at start ([use]) as the
         * speech recogniser's tag is. English until then, and in tests.
         */
        val current: Replies get() = chosen ?: DEFAULT

        /** Speak [replies] from now on. */
        fun use(replies: Replies) {
            chosen = replies
        }

        /** Speak [pack]'s replies from now on ([of]). */
        fun use(pack: LanguagePack) = use(of(pack))

        /** A registered pack's replies, read once. */
        fun of(pack: LanguagePack): Replies =
            if (pack.tag == Languages.DEFAULT.tag) DEFAULT else loaded.getOrPut(pack.tag) { load(pack) }

        /**
         * Reads and parses [pack]'s replies; a pack other than the default falls back to the default's. Throws
         * [ReplyFormatException] naming the key of a reply that does not parse.
         */
        fun load(pack: LanguagePack): Replies {
            val entries = pack.properties(PackFile.REPLIES).orEmpty()
            val messages = entries.toSortedMap().mapValues { (key, text) ->
                try {
                    ReplyFormat.parse(text)
                } catch (e: ReplyFormatException) {
                    throw ReplyFormatException("${pack.folder}/${PackFile.REPLIES.fileName}, $key: ${e.message}")
                }
            }
            val isDefault = pack.tag == Languages.DEFAULT_TAG
            return Replies(pack, messages, if (isDefault) null else DEFAULT)
        }
    }
}
