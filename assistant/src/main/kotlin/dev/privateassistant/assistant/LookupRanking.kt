package dev.privateassistant.assistant

import dev.privateassistant.core.i18n.LanguagePack
import dev.privateassistant.core.i18n.Languages
import dev.privateassistant.core.i18n.Words
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap

/**
 * The language data the lookup ranking needs: a language pack's `lookup.json` `ranking` table (docs/I18N-PLAN.md,
 * "1.9 The talker and lookups"), read through [Words]; [current] is the household's.
 *
 * None of it decides what a request means or whether to answer it. It only says, for matching a question against
 * an article's title and text:
 * - [functionWords]: words that carry no subject ("what", "does", "the", "how many"…), so they neither count for an
 *   article nor go into the shorter second search;
 * - [endings]: endings set aside before two words are compared ("boiled" and "boil", "baking" and "bake"), at most
 *   two in a row, never leaving fewer than [minStem] letters;
 * - [samePrefix]: two longer words that begin with the same this many letters count as one ("Australian" and
 *   "Australia"), as [LookupGuard] compares words.
 */
data class LookupLanguage(val functionWords: Set<String>, val endings: List<String>, val minStem: Int = 3, val samePrefix: Int = 5) {
    companion object {
        private val loaded = ConcurrentHashMap<String, LookupLanguage>()

        /**
         * [pack]'s ranking words. English's function words are question words and auxiliaries, pronouns, articles and
         * determiners, prepositions and conjunctions, and the frame of a question rather than its subject ("how long
         * does it take", "what does … mean").
         */
        fun of(pack: LanguagePack): LookupLanguage = loaded.getOrPut(pack.tag) {
            val r = Words.of(pack).lookup.ranking
            LookupLanguage(r.functionWords.toSet(), r.endings, r.minStem, r.samePrefix)
        }

        /** English's (the default pack's). */
        val ENGLISH: LookupLanguage get() = of(Languages.DEFAULT)

        /** The household's language's ([Languages.current]). */
        val current: LookupLanguage get() = of(Languages.current)
    }
}

/**
 * Chooses among Wikipedia's top hits on the tablet (docs/LOOKUP-SOURCES.md, "What was built"): retrieval ranking by
 * how much of the question's content each candidate's title and text hold. It never decides whether a question is
 * answered: the talker does that from the text, and [LookupGuard] checks it.
 *
 * A question's terms are its words without [LookupLanguage.functionWords], compared without their endings and accents
 * ([LookupLanguage.samePrefix] letters for longer words).
 * [score] is the sum of:
 * - **coverage:** the share of the question's terms found in the title or the text;
 * - **title match:** the share of the title's terms that are in the question, among those that name something
 *   ([titleTerms]), so "Don Quixote" beats "The Man Who Killed Don Quixote" for "who wrote Don Quixote", "Boiled egg"
 *   beats "Pickled egg" for boiling one, and "Eggs as food" beats "Egg, Inc." for buying one.
 * Equal scores keep Wikipedia's order.
 *
 * `finetune/talker_round2.py` has a frozen Python port of this ranking, with English's [LookupLanguage] copied in, that
 * built the talker's round-2 lookup data. A change here or in `lookup.json` does not reach it: its `check-pack` says
 * when the pack's ranking words no longer match the copy.
 */
object LookupRanking {
    /** A candidate [fits] the question when it scores at least this: it holds, say, all its terms, or half in its title. */
    const val FIT = 1.0

    data class Ranked(val article: Article, val score: Double)

    /** The question's terms: lower case, accents and endings set aside, function words left out, each once, in order. */
    fun terms(text: String, language: LookupLanguage = LookupLanguage.current): List<String> =
        words(text).filter { it !in language.functionWords }.map { stem(it, language) }.distinct()

    /** The question without its function words, as said: the shorter second search ("sauté", "al dente"). */
    fun keywords(question: String, language: LookupLanguage = LookupLanguage.current): String =
        Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)*").findAll(question).map { it.value }
            .filter { w -> words(w).none { it in language.functionWords } && words(w).isNotEmpty() }
            .joinToString(" ")

    fun score(question: String, article: Article, language: LookupLanguage = LookupLanguage.current): Double {
        val asked = terms(question, language).toSet()
        if (asked.isEmpty()) return 0.0
        fun Collection<String>.has(term: String) = any { same(it, term, language) }
        val title = titleTerms(article.title, language)
        val found = terms(article.extract, language).toSet() + title.map { it.first }
        val coverage = asked.count { found.has(it) }.toDouble() / asked.size
        if (coverage == 0.0) return 0.0
        val matched = title.map { it.first }.filter { asked.has(it) }.toSet().size
        val against = title.filter { (term, named) -> named && !asked.has(term) }.map { it.first }.toSet().size
        val titleMatch = if (matched + against == 0) 0.0 else matched.toDouble() / (matched + against)
        return coverage + titleMatch
    }

    /**
     * A title's terms, each with whether it counts against the title when the question lacks it: its first word, a
     * capitalised word (a name, as in "Egg, Inc.") or a number does; a lower-case word after the first ("food" in
     * "Eggs as food", "unit" in "Cup (unit)") only describes, so it does not. Wikipedia writes titles in sentence case.
     */
    private fun titleTerms(title: String, language: LookupLanguage): List<Pair<String, Boolean>> =
        Regex("[\\p{L}\\p{N}]+").findAll(fold(title)).map { it.value }.filter { it.length > 1 || it[0].isDigit() }
            .mapIndexedNotNull { i, w ->
                val lower = w.lowercase()
                if (lower in language.functionWords) null else stem(lower, language) to (i == 0 || !w[0].isLowerCase())
            }.toList()

    /** Best first; equal scores in Wikipedia's order; candidates holding none of the question's terms are left out. */
    fun rank(question: String, articles: List<Article>, language: LookupLanguage = LookupLanguage.current): List<Ranked> =
        articles.map { Ranked(it, score(question, it, language)) }.filter { it.score > 0.0 }.sortedByDescending { it.score }

    fun fits(ranked: List<Ranked>): Boolean = ranked.any { it.score >= FIT }

    private fun words(text: String): List<String> =
        Regex("[\\p{L}\\p{N}]+").findAll(fold(text.lowercase())).map { it.value }.filter { it.length > 1 || it[0].isDigit() }.toList()

    private fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    private fun same(a: String, b: String, language: LookupLanguage): Boolean {
        val n = language.samePrefix
        return a == b || (a.length >= n && b.length >= n && a.regionMatches(0, b, 0, n))
    }

    private fun stem(word: String, language: LookupLanguage): String {
        var w = word
        repeat(2) {
            val ending = language.endings.firstOrNull { w.endsWith(it) && w.length - it.length >= language.minStem } ?: return w
            w = w.dropLast(ending.length)
        }
        return w
    }
}
