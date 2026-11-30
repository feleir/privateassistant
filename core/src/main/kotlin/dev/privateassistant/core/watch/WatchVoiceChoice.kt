package dev.privateassistant.core.watch

import dev.privateassistant.core.Text
import dev.privateassistant.core.TvAppCatalog
import dev.privateassistant.core.i18n.NumberWords
import dev.privateassistant.core.i18n.Say
import dev.privateassistant.core.i18n.WatchWords
import dev.privateassistant.core.i18n.Words

/**
 * What is on screen after a spoken What to watch search (docs/TV.md, "What to watch by voice").
 * Held while the household picks a title or streaming service by voice or touch, then cleared.
 */
sealed interface WatchChoiceState {
    /** When this screen was shown (epoch millis), so old results expire instead of lingering. */
    val shownAtMillis: Long

    /** Multiple titles matched [query]; shown as numbered cards 1..N. */
    data class Titles(
        val query: String,
        val titles: List<WatchTitle>,
        val wantedApp: String? = null,
        override val shownAtMillis: Long = 0L,
    ) : WatchChoiceState

    /**
     * One [title] and its [options] in [countryName]. [choices] (on-TV apps, or apps to try if none are known on the
     * TV) are numbered 1..N; [suggested] is set when a single choice can be confirmed with "yes" or "play it".
     */
    data class Options(
        val title: WatchTitle,
        val options: WatchOptions,
        val countryName: String,
        val wantedApp: String? = null,
        val suggested: WatchOption? = null,
        override val shownAtMillis: Long = 0L,
        /** The title list this title was opened from, so Back returns to it without a new Watchmode request. */
        val backTo: Titles? = null,
    ) : WatchChoiceState {
        /** The playable rows numbered 1..N on screen: the TV's apps first, else catalog apps to try. */
        val choices: List<WatchOption> get() = options.onTv.ifEmpty { options.toTry }
    }
}

/** How one spoken utterance resolves while a [WatchChoiceState] is on screen. */
sealed interface WatchChoice {
    data class PickTitle(val title: WatchTitle) : WatchChoice
    data class PickOption(val option: WatchOption) : WatchChoice
    data object Cancel : WatchChoice

    /** The utterance was aimed at the choices (e.g. an out-of-range number or "play it" with several services) and needs clarifying. */
    data class Clarify(val message: String) : WatchChoice
}

/**
 * Plain-JVM voice choice logic for What to watch (docs/TV.md, "What to watch by voice"):
 * - decides whether a search has a single unambiguous title match;
 * - builds the concise spoken summary for titles or streaming options (and picks [WatchChoiceState.Options.suggested]);
 * - resolves a follow-up utterance (number, ordinal, service name, title name, yes/"play it", no/cancel) from pack data
 *   ([WatchWords], [NumberWords]) BEFORE the command model or FunctionGemma runs, so "play it" opens the chosen title
 *   instead of sending an OK key press, while unrelated requests ("turn off the kitchen") return null and pass through.
 */
object WatchVoiceChoice {
    /** Maximum title cards shown for a spoken search (matches the six ordinals in the pack). */
    const val MAX_TITLES = 6

    /** Maximum titles read aloud in the spoken summary (more stay visible on screen). */
    const val MAX_SPOKEN_TITLES = 3

    /** Maximum streaming services read aloud in a summary. */
    const val MAX_SPOKEN_APPS = 3

    /**
     * When [titles] has one clear match for [query]: either Watchmode returned a single title, or exactly one title's
     * name equals [query] (ignoring case, accents and punctuation). Two remakes with the same name return null so the
     * household can pick by year.
     */
    fun singleTitle(query: String, titles: List<WatchTitle>): WatchTitle? {
        if (titles.isEmpty()) return null
        if (titles.size == 1) return titles.single()
        val q = norm(query)
        if (q.isEmpty()) return null
        val exact = titles.filter { norm(it.name) == q }
        return exact.singleOrNull()
    }

    /** Spoken summary of up to [MAX_SPOKEN_TITLES] numbered titles ("I found 4 matches: 1, Dune from 2021; …"). */
    fun describeTitles(titles: List<WatchTitle>): String =
        Say.Watch.foundTitles(titles.size, numberedTitles(titles))

    /** Numbered list of up to [MAX_SPOKEN_TITLES] titles ("1, Dune from 2021; 2, Dune: Part Two from 2024"). */
    fun numberedTitles(titles: List<WatchTitle>): String =
        titles.take(MAX_SPOKEN_TITLES).mapIndexed { i, t ->
            val n = i + 1
            if (t.year != null) Say.Watch.titleItemYear(n, t.name, t.year) else Say.Watch.titleItem(n, t.name)
        }.joinToString("; ")

    /**
     * Spoken summary for [title]'s [options] in [countryName], and the single [WatchOption] that "yes" / "play it"
     * confirms (null when the user must choose among several or none is playable).
     */
    fun describeOptions(
        title: WatchTitle,
        options: WatchOptions,
        countryName: String,
        wantedApp: String? = null,
    ): Pair<String, WatchOption?> {
        val playable = options.onTv.ifEmpty { options.toTry }
        val tryingOnly = options.onTv.isEmpty() && options.toTry.isNotEmpty()
        if (playable.isEmpty()) {
            val elsewhere = options.elsewhere.map { it.name }.distinct()
            val msg = if (elsewhere.isEmpty()) {
                Say.Watch.nowhere(title.name, countryName)
            } else {
                Say.Watch.notOnTvElsewhere(title.name, countryName, joinAnd(elsewhere.take(MAX_SPOKEN_APPS)))
            }
            return msg to null
        }

        // Distinct service names in display order (sub/free before rent/buy).
        val distinct = playable.distinctBy { norm(it.appName ?: it.name) }

        if (!wantedApp.isNullOrBlank()) {
            val matched = findOptionByService(wantedApp, playable)
            if (matched != null) {
                val app = matched.appName ?: matched.name
                val msg = if (matched.canTry) Say.Watch.confirmTry(title.name, app) else Say.Watch.confirmOne(title.name, app)
                return msg to matched
            }
            // Not on the app the user asked for: say so and offer what is available.
            if (distinct.size == 1) {
                val only = distinct.single()
                val app = only.appName ?: only.name
                return Say.Watch.notOnAppOne(title.name, wantedApp, app) to only
            }
            val apps = joinAnd(distinct.take(MAX_SPOKEN_APPS).map { it.appName ?: it.name })
            return Say.Watch.notOnAppMany(title.name, wantedApp, apps) to null
        }

        if (distinct.size == 1) {
            val only = distinct.single()
            val app = only.appName ?: only.name
            val msg = if (tryingOnly) Say.Watch.confirmTry(title.name, app) else Say.Watch.confirmOne(title.name, app)
            return msg to only
        }

        val apps = joinAnd(distinct.take(MAX_SPOKEN_APPS).map { it.appName ?: it.name })
        val msg = if (tryingOnly) Say.Watch.pickTry(title.name, apps) else Say.Watch.pickService(title.name, apps)
        return msg to null
    }

    /**
     * When the user already picked a title from a list by voice, returns the single option to open directly on the TV
     * without a second confirmation prompt: an app already on the household's TV that is either the only playable
     * choice or the specific [wantedApp] they asked for. Returns null when several apps match, the app is only a
     * "Try on TV" candidate, or the title is not on [wantedApp].
     */
    fun autoPlayOption(options: WatchOptions, wantedApp: String? = null): WatchOption? {
        val onTv = options.onTv
        if (onTv.isEmpty()) return null
        if (!wantedApp.isNullOrBlank()) return findOptionByService(wantedApp, onTv)
        val distinct = onTv.distinctBy { norm(it.appName ?: it.name) }
        return if (distinct.size == 1) distinct.single() else null
    }

    /**
     * Resolves [utterance] against the [state] currently on screen, or returns null when [utterance] is not a choice
     * for it (e.g. a lights or timer command), so the assistant handles it normally.
     */
    fun resolve(
        utterance: String,
        state: WatchChoiceState,
        words: WatchWords = Words.current.values.watch,
        numbers: NumberWords = Words.current.values.numbers,
    ): WatchChoice? {
        val cleaned = norm(utterance)
        if (cleaned.isEmpty()) return null

        // 1. Explicit cancel / no ("no", "cancel", "never mind").
        if (cleaned in words.no) return WatchChoice.Cancel

        // 2. Number or ordinal ("1", "two", "the second one", "play number 3"), ONLY when all other tokens are fillers,
        //    so "turn on bed light 1" or "set a timer for 2 minutes" is never mistaken for a choice.
        parsePosition(cleaned, words, numbers)?.let { pos ->
            return when (state) {
                is WatchChoiceState.Titles -> {
                    val picked = state.titles.getOrNull(pos - 1)
                    if (picked != null) WatchChoice.PickTitle(picked)
                    else WatchChoice.Clarify(Say.Watch.whichNumber(state.titles.size))
                }
                is WatchChoiceState.Options -> {
                    val choices = state.choices
                    if (choices.isEmpty()) return null
                    val picked = choices.getOrNull(pos - 1)
                    if (picked != null) WatchChoice.PickOption(picked)
                    else WatchChoice.Clarify(Say.Watch.whichNumber(choices.size))
                }
            }
        }

        // 3. Confirmation ("yes", "play it", "open it").
        if (cleaned in words.yes) {
            return when (state) {
                is WatchChoiceState.Options -> when {
                    state.suggested != null -> WatchChoice.PickOption(state.suggested)
                    state.choices.size == 1 -> WatchChoice.PickOption(state.choices.single())
                    state.choices.size > 1 -> WatchChoice.Clarify(
                        Say.Watch.whichApp(joinOr(state.choices.map { it.appName ?: it.name }.distinct().take(MAX_SPOKEN_APPS))),
                    )
                    else -> null
                }
                is WatchChoiceState.Titles -> WatchChoice.Clarify(Say.Watch.whichNumber(state.titles.size))
            }
        }

        // 4. Service name (Options) or title name (Titles), trying the full text first, then with choice fillers dropped
        //    ("play it on Netflix" → "netflix", "Apple TV+" → "apple tv+").
        val stripped = stripFillers(cleaned, words.fillers)
        val candidates = listOf(cleaned, stripped).filter { it.isNotEmpty() }.distinct()
        if (candidates.isEmpty()) return null

        return when (state) {
            is WatchChoiceState.Options -> {
                val choices = state.choices
                if (choices.isEmpty()) return null
                candidates.firstNotNullOfOrNull { findOptionByService(it, choices) }?.let { WatchChoice.PickOption(it) }
            }
            is WatchChoiceState.Titles -> {
                candidates.firstNotNullOfOrNull { findTitleByName(it, state.titles) }?.let { WatchChoice.PickTitle(it) }
            }
        }
    }

    /** Matches a spoken service name ("Netflix", "Disney plus", "Prime") against [options] (best offer first). */
    internal fun findOptionByService(spoken: String, options: List<WatchOption>): WatchOption? {
        val want = norm(spoken)
        if (want.isEmpty()) return null
        val wantCompact = want.replace(" ", "")
        val wantPlus = want.replace(" plus", "+").replace("plus", "+").trim()
        val catalogPkg = TvAppCatalog.byName(spoken)?.packageName
            ?: TvAppCatalog.byName(wantPlus)?.packageName

        val matches = options.filter { o ->
            val labels = listOfNotNull(o.appName, o.name).map(::norm)
            val labelMatch = labels.any { label ->
                label == want ||
                    label == wantPlus ||
                    label.replace("+", " plus").trim() == want ||
                    label.replace("+", "").trim() == want ||
                    label.replace(" ", "") == wantCompact ||
                    (want.length >= 4 && label.split(' ').any { it == want })
            }
            val pkgMatch = catalogPkg != null && (o.packageName == catalogPkg || catalogPkg in o.packages)
            labelMatch || pkgMatch
        }
        if (matches.isEmpty()) return null
        // Multiple offers (e.g. subscription and buy) on the same service: pick the best-ordered one (WatchChoices order).
        val distinctServices = matches.map { norm(it.appName ?: it.name) }.distinct()
        return if (distinctServices.size == 1) matches.first() else null
    }

    /** Matches a spoken title name (optionally with its year) uniquely against [titles]. */
    private fun findTitleByName(spoken: String, titles: List<WatchTitle>): WatchTitle? {
        val exact = titles.filter { t ->
            val name = norm(t.name)
            spoken == name || (t.year != null && spoken == "$name ${t.year}")
        }
        return exact.singleOrNull()
    }

    /**
     * Parses a 1-based position when [cleaned] contains exactly one number/ordinal and every other token is in
     * [WatchWords.fillers]. When an ordinal is present ("the second one", "play the first one"), a filler that is also
     * a number word ("one") counts as a filler rather than a second number. Returns null for any other sentence.
     */
    private fun parsePosition(cleaned: String, words: WatchWords, numbers: NumberWords): Int? {
        val tokens = cleaned.split(' ').filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return null
        val fillers = words.fillers.toSet()
        val ordinalIndex = tokens.indexOfFirst { it in words.ordinals }
        if (ordinalIndex >= 0) {
            // Exactly one ordinal, and every other token must be a filler ("the", "one", "play", ...).
            for (i in tokens.indices) {
                if (i != ordinalIndex && tokens[i] !in fillers) return null
            }
            return words.ordinals[tokens[ordinalIndex]]?.takeIf { it >= 1 }
        }
        var found: Int? = null
        for (tok in tokens) {
            val n = cardinalNumber(tok, numbers.units)
            if (n != null) {
                if (found != null) return null
                found = n
            } else if (tok !in fillers) {
                return null
            }
        }
        return found?.takeIf { it >= 1 }
    }

    private fun cardinalNumber(token: String, units: Map<String, Int>): Int? {
        units[token]?.takeIf { it in 1..9 }?.let { return it }
        token.toIntOrNull()?.takeIf { it in 1..99 }?.let { return it }
        return null
    }

    private fun stripFillers(cleaned: String, fillers: List<String>): String {
        val drop = fillers.toSet()
        return cleaned.split(' ').filter { it.isNotEmpty() && it !in drop }.joinToString(" ")
    }

    /** Lower-case, accents folded, keeping letters, digits and `+` (for Disney+, Apple TV+). */
    fun norm(text: String): String =
        Text.fold(text).replace(Regex("[^\\p{L}\\p{N}+]+"), " ").replace(Regex("\\s+"), " ").trim()

    private fun joinAnd(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> Say.Lists.and(items.dropLast(1).joinToString(", "), items.last())
    }

    private fun joinOr(items: List<String>): String = when (items.size) {
        0 -> ""
        1 -> items[0]
        else -> Say.Lists.or(items.dropLast(1).joinToString(", "), items.last())
    }
}
