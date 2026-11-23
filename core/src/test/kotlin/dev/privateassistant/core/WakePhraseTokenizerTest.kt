package dev.privateassistant.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WakePhraseTokenizerTest {
    private val tokenizer = WakePhraseTokenizer.load(javaClass.getResourceAsStream("/kws-bpe.model")!!.readBytes())

    /** 260 phrases segmented by the real SentencePiece library must come out identically. */
    @Test
    fun matchesSentencePiece() {
        val expected = Json.parseToJsonElement(javaClass.getResourceAsStream("/kws-expected.json")!!.readBytes().decodeToString()).jsonObject
        val wrong = expected.entries.mapNotNull { (phrase, pieces) ->
            val want = pieces.jsonArray.joinToString(" ") { it.jsonPrimitive.content }
            val got = tokenizer.tokenize(phrase)
            if (got == want) null else "$phrase: want [$want] got [$got]"
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    fun handlesCaseSpacingAndRejectsWhatTheModelCannotHear() {
        assertEquals("▁HE Y ▁HOME", tokenizer.tokenize("  Hey   home "))
        assertNull(tokenizer.tokenize(""))
        assertNull(tokenizer.tokenize("hey 2 home"))
        assertNull(tokenizer.tokenize("olé casa"))
    }
}
