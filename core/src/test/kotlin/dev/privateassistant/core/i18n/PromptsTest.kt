package dev.privateassistant.core.i18n

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The prompts catalogue (phase 0.6b): English has exactly the keys [Prompts] declares, each with the placeholders the
 * code passes. Every pack is checked against English in LanguagePackTest; the rendered prompts, byte for byte, in
 * `PromptsGoldenTest` (assistant).
 */
class PromptsTest {
    private val english = Prompts.DEFAULT

    @Test
    fun englishHasEveryDeclaredKeyWithItsPlaceholders() {
        assertEquals(Prompts.KEYS.keys.sorted(), english.keys.sorted(), "lang/en/prompts.properties has exactly Prompts.KEYS")
        for ((key, names) in Prompts.KEYS) {
            assertEquals(names, english.message(key)!!.placeholders.keys, "$key's placeholders")
        }
    }

    @Test
    fun everyPromptFormatsWithTheValuesTheCodePasses() {
        for ((key, names) in Prompts.KEYS) {
            val text = english.format(key, names.associateWith { "<$it>" })
            assertTrue(text.isNotBlank() && '{' !in text && '}' !in text, "$key: $text")
        }
        assertEquals("Now: <time>", english.commandTime("<time>"))
        assertEquals("Request: hello", english.commandRequest("hello"))
        // A value is put in as it is, braces and all: what the user said is never parsed as a prompt.
        assertEquals("User: {name} isn't a placeholder", english.commandUser("{name} isn't a placeholder"))
    }

    @Test
    fun theTimePatternFormatsInThePacksLocale() {
        for (pack in Languages.all) {
            val prompts = Prompts.of(pack)
            DateTimeFormatter.ofPattern(prompts.commandTimePattern(), pack.locale).format(LocalDateTime.of(2026, 11, 28, 18, 25))
        }
        assertEquals("Saturday 28 November 2026, 18:25", LocalDateTime.of(2026, 11, 28, 18, 25).format(DateTimeFormatter.ofPattern(english.commandTimePattern(), Languages.DEFAULT.locale)))
    }

    @Test
    fun theLookupPromptQuotesTheCataloguesDecline() {
        val decline = Say.Lookup.decline()
        assertTrue("say \"$decline\"" in english.lookupSystem(decline), "one sentence, from replies.properties' lookup.decline")
    }
}
