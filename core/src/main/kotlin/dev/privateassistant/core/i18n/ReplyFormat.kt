package dev.privateassistant.core.i18n

import dev.privateassistant.core.ClockFormat

/** A reply in `replies.properties` that does not parse: [ReplyFormat]'s syntax, with where it went wrong. */
class ReplyFormatException(message: String) : IllegalArgumentException(message)

/**
 * The replies catalogue's message syntax (docs/ADDING-A-LANGUAGE.md §2.1, `replies.properties`), a small part of ICU MessageFormat:
 *
 * - `{name}`: the argument's value. A number is written without a fraction when it is whole (`7`, `2.5`).
 * - `{n, plural, =0 {…} one {…} other {…}}`: a branch by the number's plural category in the pack's language
 *   ([PluralRules]), an exact `=N` first. In the branch, `#` is the number.
 * - `{x, select, on {…} off {…} other {…}}`: a branch by the argument's value.
 *
 * Every plural and select has an `other` branch. Branches hold text and further placeholders, and keep their spaces.
 * Unlike ICU, an apostrophe is always text (English is full of them), and there is no quoting: `{` and `}` are always
 * syntax, and `#` is text outside a plural. Names are letters, digits and `_`.
 */
object ReplyFormat {
    enum class Kind { PLAIN, PLURAL, SELECT }

    /** Parses [text]; throws [ReplyFormatException] when it is malformed. */
    fun parse(text: String): Message = Parser(text).message()

    /** One parsed reply. [format] it with the values of its [placeholders]. */
    class Message internal constructor(val source: String, private val parts: List<Part>) {
        /** Each placeholder's name and kind, in order of first use. */
        val placeholders: Map<String, Kind>

        /** Each plural's and select's branch names (`one`, `=0`, `on`, `other`), by placeholder. */
        val selectors: Map<String, Set<String>>

        init {
            val kinds = LinkedHashMap<String, Kind>()
            val branches = LinkedHashMap<String, MutableSet<String>>()
            fun walk(list: List<Part>) {
                for (p in list) {
                    val (name, kind) = when (p) {
                        is Part.Arg -> p.name to Kind.PLAIN
                        is Part.Choice -> p.name to if (p.plural) Kind.PLURAL else Kind.SELECT
                        else -> continue
                    }
                    // A plural's or a select's value may also be written plainly ("{n} days"): the name is that kind.
                    val before = kinds[name]
                    when {
                        before == null || before == Kind.PLAIN -> kinds[name] = kind
                        kind != Kind.PLAIN && kind != before -> throw ReplyFormatException("\"$source\": {$name} is used as $before and as $kind")
                    }
                    if (p is Part.Choice) {
                        branches.getOrPut(name) { LinkedHashSet() } += p.cases.keys
                        p.cases.values.forEach(::walk)
                    }
                }
            }
            walk(parts)
            placeholders = kinds
            selectors = branches
        }

        /**
         * The reply with [args] in place. Arguments it does not use are ignored; a placeholder without a value is an
         * error ([IllegalArgumentException]).
         */
        fun format(args: Map<String, Any?>, plural: PluralRules.Rule): String {
            val out = StringBuilder()
            write(parts, args, plural, null, out)
            return out.toString()
        }

        private fun write(list: List<Part>, args: Map<String, Any?>, plural: PluralRules.Rule, number: Number?, out: StringBuilder) {
            for (p in list) when (p) {
                is Part.Text -> out.append(p.text)
                Part.Pound -> out.append(number(number ?: error("# outside a plural")))
                is Part.Arg -> out.append(value(p.name, args).let { if (it is Number) number(it) else it.toString() })
                is Part.Choice -> {
                    val v = value(p.name, args)
                    if (p.plural) {
                        val n = v as? Number ?: throw IllegalArgumentException("\"$source\": {${p.name}} is a plural, so it needs a number, not \"$v\"")
                        val exact = p.cases.entries.firstOrNull { (k, _) -> k.startsWith("=") && k.substring(1).toDouble() == n.toDouble() }?.value
                        val branch = exact ?: p.cases[plural.category(n)] ?: p.cases.getValue(OTHER)
                        write(branch, args, plural, n, out)
                    } else {
                        write(p.cases[v.toString()] ?: p.cases.getValue(OTHER), args, plural, number, out)
                    }
                }
            }
        }

        private fun value(name: String, args: Map<String, Any?>): Any =
            args[name] ?: throw IllegalArgumentException("\"$source\": no value for {$name}")

        override fun toString(): String = source
    }

    /**
     * "7", "2.5", "-40": a whole number without its fraction; a fraction with the language's decimal separator
     * ([ClockFormat.decimal]: "2,5" in Spanish).
     */
    fun number(n: Number): String {
        val d = n.toDouble()
        return when {
            n is Long || n is Int || n is Short || n is Byte -> n.toString()
            d == Math.rint(d) && Math.abs(d) < 1e15 -> d.toLong().toString()
            else -> ClockFormat.current.decimal(n.toString())
        }
    }

    private const val OTHER = "other"

    internal sealed interface Part {
        data class Text(val text: String) : Part
        data class Arg(val name: String) : Part
        data class Choice(val name: String, val plural: Boolean, val cases: Map<String, List<Part>>) : Part
        data object Pound : Part
    }

    private class Parser(private val text: String) {
        private var i = 0

        fun message(): Message {
            val parts = parts(inPlural = false, nested = false)
            if (i < text.length) fail("an unmatched }")
            return Message(text, parts)
        }

        private fun fail(what: String): Nothing = throw ReplyFormatException("\"$text\": $what at character ${i + 1}")

        /** Text and placeholders up to the end, or (when [nested]) up to the `}` that closes a branch. */
        private fun parts(inPlural: Boolean, nested: Boolean): List<Part> {
            val out = ArrayList<Part>()
            val run = StringBuilder()
            fun flush() {
                if (run.isNotEmpty()) out += Part.Text(run.toString()).also { run.clear() }
            }
            while (i < text.length) {
                when (val c = text[i]) {
                    '{' -> {
                        flush()
                        i++
                        out += placeholder(inPlural)
                    }
                    '}' -> {
                        if (!nested) fail("an unmatched }")
                        flush()
                        return out
                    }
                    '#' -> if (inPlural) {
                        flush()
                        out += Part.Pound
                        i++
                    } else {
                        run.append(c)
                        i++
                    }
                    else -> {
                        run.append(c)
                        i++
                    }
                }
            }
            if (nested) fail("a branch without its closing }")
            flush()
            return out
        }

        /** After `{`: `name}`, or `name, plural|select, cases}`. */
        private fun placeholder(inPlural: Boolean): Part {
            val name = word("a placeholder's name")
            if (!Regex("[A-Za-z0-9_]+").matches(name)) fail("\"$name\" is not a placeholder name")
            skipSpaces()
            if (peek() == '}') {
                i++
                return Part.Arg(name)
            }
            expect(',')
            val type = word("plural or select")
            val plural = when (type) {
                "plural" -> true
                "select" -> false
                else -> fail("\"$type\" is not plural or select")
            }
            skipSpaces()
            expect(',')
            val cases = LinkedHashMap<String, List<Part>>()
            while (true) {
                skipSpaces()
                if (peek() == '}') {
                    i++
                    break
                }
                val selector = word("a branch name")
                if (plural && selector.startsWith("=") && selector.substring(1).toDoubleOrNull() == null) fail("\"$selector\" is not =<number>")
                if (selector in cases) fail("the branch \"$selector\" twice")
                skipSpaces()
                expect('{')
                cases[selector] = parts(inPlural = inPlural || plural, nested = true)
                expect('}')
            }
            if (OTHER !in cases) fail("{$name, $type} without an \"other\" branch")
            return Part.Choice(name, plural, cases)
        }

        private fun peek(): Char? = text.getOrNull(i)

        private fun skipSpaces() {
            while (i < text.length && text[i].isWhitespace()) i++
        }

        private fun expect(c: Char) {
            if (peek() != c) fail("'$c' expected")
            i++
        }

        /** A name or branch selector: up to a space, a comma or a brace. */
        private fun word(what: String): String {
            skipSpaces()
            val start = i
            while (i < text.length && !text[i].isWhitespace() && text[i] !in ",{}") i++
            if (i == start) fail("$what expected")
            return text.substring(start, i)
        }
    }
}

/**
 * Plural categories by language, from CLDR (https://cdn.jsdelivr.net/npm/cldr-core@46.0.0/supplemental/plurals.json).
 * A new language whose rule is not here needs one (a few lines): its pack is refused until then. The rules are applied
 * to the number's value, so 1.0 is "one" in English (CLDR's "1.0" is "other": a written number's visible fraction
 * digits count there, and the replies pass numbers, not their text).
 */
object PluralRules {
    class Rule(val categories: Set<String>, private val pick: (Double) -> String) {
        fun category(n: Number): String = pick(n.toDouble())
    }

    private fun whole(n: Double) = n == Math.rint(n) && !n.isInfinite()

    private val RULES: Map<String, Rule> = mapOf(
        // one: i = 1 and v = 0.
        "en" to Rule(setOf("one", "other")) { n -> if (n == 1.0) "one" else "other" },
        // one: n = 1; many: e = 0 and i != 0 and i % 1000000 = 0 and v = 0 (and the e != 0..5 forms, not used here).
        "es" to Rule(setOf("one", "many", "other")) { n ->
            when {
                n == 1.0 -> "one"
                whole(n) && n != 0.0 && Math.abs(n) % 1_000_000 == 0.0 -> "many"
                else -> "other"
            }
        },
    )

    /** The rule for a language (`en`, `es`), or null when there is none yet. */
    fun of(language: String): Rule? = RULES[language.lowercase()]
}
