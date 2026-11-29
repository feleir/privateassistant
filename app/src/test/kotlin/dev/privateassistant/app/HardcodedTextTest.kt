package dev.privateassistant.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No new hard-coded screen text (i18n step 0.3, docs/ADDING-A-LANGUAGE.md §2.3): words on screen come from string resources,
 * so a language can be added by adding files. Android lint's HardcodedText checks only XML layouts, not Compose.
 *
 * The test reads every Kotlin file under `src/main` and fails on a string literal with a letter in it (outside its
 * `$templates`) that is passed
 * - as the first argument of `Text(` or of one of the app's own text composables ([TEXT_CALLS]), or of a call that
 *   shows or keeps a message (`report("…")`, `fail("…")`),
 * - as the second argument of [SECOND_TEXT_CALLS] (`LabeledButton(icon, "…")`, `fail(status, "…")`), or
 * - as a text parameter by name ([TEXT_PARAMS]: `contentDescription = "…"`, `onClickLabel = "…"`, and the messages
 *   kept for a screen, `problem = "…"`, `loadProblem = "…"`).
 *
 * Text built outside Android (drivers, stores, plain JVM code the tests call) comes from the replies catalogue
 * (`Say`, core/src/main/resources/lang/en/replies.properties) instead, in the household's language.
 *
 * A literal made only of symbols, digits and templates ("$count", "•  $line", "✕") passes. Deliberate literals
 * (brand names) go in [ALLOWED_LITERALS]; a whole file goes in [ALLOWED_FILES] only while it is being moved.
 */
class HardcodedTextTest {
    @Test
    fun noScreenTextIsHardCoded() {
        val root = File("src/main/kotlin")
        assertTrue("run from the app module: ${root.absolutePath}", root.isDirectory)
        val found = root.walkTopDown().filter { it.isFile && it.extension == "kt" && it.name !in ALLOWED_FILES }
            .flatMap { file -> findIn(file.readText()).map { (line, literal) -> "${file.relativeTo(root)}:$line  \"$literal\"" } }
            .toList()
        assertTrue(
            "Screen text must come from string resources (stringResource / context.getString) or the replies catalogue " +
                "(Say), not a literal. Move it into res/values or replies.properties, or, for a brand name or symbol, add " +
                "it to HardcodedTextTest.ALLOWED_LITERALS:\n" +
                found.joinToString("\n"),
            found.isEmpty(),
        )
    }

    @Test
    fun theCheckFindsWhatItShould() {
        val source = """
            Text("Hello there")
            Text(text = "Named")
            Note("A note")
            LabeledButton(Icons.Default.Home, "TV home", { })
            Box(Modifier.clickable(onClickLabel = "Open it") { })
            Icon(icon, contentDescription = "More to the right")
            builder.setContentTitle("Assistant is listening")
            Text("${'$'}count")
            Text("•  ${'$'}line")
            Text("${'$'}{stringResource(R.string.x)} · ${'$'}{size()}")
            Text("✕")
            Text(stringResource(R.string.x))
            val a by animateColorAsState(c, label = "card fill")
            val b by animateDpAsState(
                if (on) 1.dp else 2.dp,
                tween(300), label = "orb slot",
            )
            Text("Moonshine")
            report("Couldn't do it")
            fail(SamsungLinkStatus.NOT_FOUND, "Nothing answered at ${'$'}host")
            fail(null, "Try again")
            fail("Lost it")
            fail(VoiceNotice(Say.Voice.wentWrong(), VoiceNotice.Kind.FAILURE))
            problem = "Routines restored"
            loadProblem = "Settings restored"
            _problem.value = Say.Driver.samsungClosed()
        """.trimIndent()
        val literals = findIn(source).map { it.second }
        kotlin.test.assertEquals(
            listOf(
                "Hello there", "Named", "A note", "TV home", "Open it", "More to the right", "Assistant is listening",
                "Couldn't do it", "Nothing answered at ${'$'}host", "Try again", "Lost it", "Routines restored", "Settings restored",
            ),
            literals,
        )
    }

    companion object {
        /** The app's composables (and builders) whose first text argument is screen text. */
        private val TEXT_CALLS = listOf(
            "Text", "Note", "Problem", "QuietButton", "BigButton", "SubHeading", "SectionLabel", "NavRow", "ValueRow",
            "ToggleRow", "ChoiceChip", "MoreInfo", "PictureChoice", "VoiceRow", "PinConfirmButton", "ConfirmButton",
            "SidePanel", "BackLink", "UnlockToContinue", "setContentTitle", "setContentText", "showSnackbar", "report", "fail",
        )

        /** Calls whose second argument is the text: after an icon, or after a status (`fail(status, "…")`). */
        private val SECOND_TEXT_CALLS = listOf("LabeledButton", "fail")

        /** Text parameters passed by name. `label` is skipped in animations, where it only names the animation. */
        private val TEXT_PARAMS = listOf(
            "text", "title", "label", "contentDescription", "onClickLabel", "onLongClickLabel", "stateDescription",
            "paneTitle", "actionLabel", "placeholder", "supportingText", "question", "confirmLabel", "problem", "loadProblem",
        )

        /** Literals that stay as they are in every language: brand and product names. */
        val ALLOWED_LITERALS = setOf("Moonshine", "Casambi", "Android TV", "Wikipedia", "GitHub", "FunctionGemma", "Qwen3-0.6B")

        /** Files whose screen text is still being moved: none since step 0.3 was finished. */
        val ALLOWED_FILES = emptySet<String>()

        private val ANIMATION = Regex("""animate\w*|\w*Transition|Crossfade|AnimatedContent""")

        /** The name of the call whose argument list holds [at]: "animateDpAsState" for its `label = …`. */
        private fun enclosingCall(s: String, at: Int): String {
            var depth = 0
            var i = at - 1
            while (i >= 0) {
                when (s[i]) {
                    ')' -> depth++
                    '(' -> if (depth == 0) break else depth--
                }
                i--
            }
            var j = i
            while (j > 0 && (s[j - 1].isLetterOrDigit() || s[j - 1] == '_')) j--
            return if (i > 0) s.substring(j, i) else ""
        }

        private val starts: Regex = run {
            val calls = TEXT_CALLS.joinToString("|")
            val secondCalls = SECOND_TEXT_CALLS.joinToString("|")
            val params = TEXT_PARAMS.joinToString("|")
            Regex("""(?<!\w)(?:(?:$calls)\(\s*|(?:$secondCalls)\(\s*[\w.]+(?:\([^()]*\))?\s*,\s*)(?=")|(?<![\w.])(?:$params)\s*=\s*(?=")""")
        }

        /** (line, literal) for each flagged literal in [source]. */
        fun findIn(source: String): List<Pair<Int, String>> {
            val out = ArrayList<Pair<Int, String>>()
            for (m in starts.findAll(source)) {
                val at = m.range.last + 1
                if (source.startsWith("\"\"\"", at)) continue
                if (m.value.trimStart().startsWith("label") && ANIMATION.matches(enclosingCall(source, m.range.first))) continue
                val (literal, words) = readLiteral(source, at) ?: continue
                if (!words.any { it.isLetter() } || literal in ALLOWED_LITERALS) continue
                out += source.substring(0, at).count { it == '\n' } + 1 to literal
            }
            return out
        }

        /** The Kotlin string literal starting at [start] (a quote), and its text without templates; null if unreadable. */
        private fun readLiteral(s: String, start: Int): Pair<String, String>? {
            var i = start + 1
            val words = StringBuilder()
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '"' -> return s.substring(start + 1, i) to words.toString()
                    c == '\n' -> return null
                    c == '\\' -> { words.append(s.getOrElse(i + 1) { ' ' }); i += 2; continue }
                    c == '$' && s.getOrNull(i + 1) == '{' -> {
                        var depth = 1
                        i += 2
                        while (i < s.length && depth > 0) {
                            when (s[i]) {
                                '{' -> depth++
                                '}' -> depth--
                                '"' -> { // a string inside the template: skip it
                                    i++
                                    while (i < s.length && s[i] != '"') i += if (s[i] == '\\') 2 else 1
                                }
                            }
                            i++
                        }
                        continue
                    }
                    c == '$' && s.getOrNull(i + 1)?.let { it.isLetter() || it == '_' } == true -> {
                        i++
                        while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                        continue
                    }
                    else -> words.append(c)
                }
                i++
            }
            return null
        }
    }
}
