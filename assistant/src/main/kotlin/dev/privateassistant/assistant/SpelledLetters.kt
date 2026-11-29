package dev.privateassistant.assistant

import dev.privateassistant.core.Text

/**
 * Joins a word spelled out letter by letter back into one word, before anything reads the request: speech recognisers
 * write an acronym as its letters ("turn on the T V lights", "T.V. off", "put B B C on"), and then no name of the home
 * matches. It is a rule about how letters are written, the same in every language, not a list of words:
 *
 * - Two or more single **capital** letters in a row, separated by spaces or dots ("T V", "T. V.", "T.V.", "B B C"),
 *   become one word ("TV", "BBC"). A lone capital ("I") is left alone.
 * - Single letters in any case ("t v", from a recogniser that writes small letters) are joined only where, joined, they
 *   are a word of one of the home's own [names] (a light, group, room, scene or TV app): "a" in "put on a t v" stays a
 *   word. Within a run of letters the longest such word is taken first, so "A T V off" in a home with a "TV" is
 *   "A TV off".
 *
 * Text without such letters is returned unchanged, so ordinary requests reach the models exactly as heard.
 */
object SpelledLetters {
    /** One word that may be part of a spelled run: its letters, where its letters end, and whether a run may go on. */
    private class Piece(val start: Int, val coreEnd: Int, val letters: String, val endsRun: Boolean) {
        val upper = letters.all { Character.isUpperCase(it) }
    }

    /** A single letter, with or without a dot ("T", "T."), or letters joined by dots ("T.V.", "T.V"). */
    private val LETTERS = Regex("""\p{L}\.?|\p{L}(?:\.\p{L})+\.?""")

    /** Punctuation after the last letter of a run that ends the run and stays where it is ("T V, please"). */
    private const val CLOSING = ",;:!?"

    fun join(text: String, names: Collection<String> = emptyList()): String {
        val pieces = Regex("""\S+""").findAll(text).map { word ->
            val raw = word.value
            val core = raw.trimEnd { it in CLOSING }
            if (!LETTERS.matches(core)) null
            else Piece(word.range.first, word.range.first + core.length, core.filter { it != '.' }, endsRun = core.length < raw.length)
        }.toList()
        if (pieces.none { it != null }) return text
        val words = homeWords(names)
        val out = StringBuilder(text)
        // Runs of consecutive pieces, replaced from the end so the earlier offsets stay right.
        val runs = ArrayList<List<Piece>>()
        var run = ArrayList<Piece>()
        for (piece in pieces) {
            if (piece == null) {
                if (run.isNotEmpty()) runs += run
                run = ArrayList()
                continue
            }
            run += piece
            if (piece.endsRun) {
                runs += run
                run = ArrayList()
            }
        }
        if (run.isNotEmpty()) runs += run
        for (r in runs.asReversed()) {
            for ((from, to, joined) in joins(r, 0, r.size, words).asReversed()) {
                out.replace(r[from].start, r[to - 1].coreEnd, joined)
            }
        }
        return out.toString()
    }

    /** Which pieces of [run] in [lo] until [hi] become one word: (first, end, the word), in order. */
    private fun joins(run: List<Piece>, lo: Int, hi: Int, words: Set<String>): List<Triple<Int, Int, String>> {
        if (hi - lo <= 0) return emptyList()
        // The longest stretch that spells a name of the home, the leftmost of equals.
        var best: Pair<Int, Int>? = null
        for (i in lo until hi) {
            for (j in i + 1..hi) {
                val letters = letters(run, i, j)
                if (letters.length < 2 || Text.fold(letters) !in words) continue
                val b = best
                if (b == null || letters.length > letters(run, b.first, b.second).length) best = i to j
            }
        }
        best?.let { (i, j) -> return joins(run, lo, i, words) + Triple(i, j, letters(run, i, j)) + joins(run, j, hi, words) }
        // Otherwise each stretch of capitals ("a T V show": "T V").
        val out = ArrayList<Triple<Int, Int, String>>()
        var i = lo
        while (i < hi) {
            if (!run[i].upper) {
                i++
                continue
            }
            var j = i
            while (j < hi && run[j].upper) j++
            val letters = letters(run, i, j)
            if (letters.length >= 2) out += Triple(i, j, letters)
            i = j
        }
        return out
    }

    private fun letters(run: List<Piece>, from: Int, to: Int) = (from until to).joinToString("") { run[it].letters }

    /** The words of the home's names, folded as names are compared ([Text.fold]), of two letters or more. */
    private fun homeWords(names: Collection<String>): Set<String> =
        names.flatMap { Text.fold(it).split(Regex("""[^\p{L}\p{N}]+""")) }.filter { it.length >= 2 }.toSet()
}
