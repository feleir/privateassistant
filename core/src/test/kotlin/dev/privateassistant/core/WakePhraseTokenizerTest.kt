package dev.privateassistant.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    /** sherpa-onnx's hotwords need the vocabulary as `bpe.vocab`: every piece, in id order, with its score. */
    @Test
    fun writesTheVocabularyForHotwords() {
        val model = javaClass.getResourceAsStream("/kws-bpe.model")!!.readBytes()
        val lines = WakePhraseTokenizer.vocabFile(model).lines().filter { it.isNotEmpty() }
        assertEquals(500, lines.size)
        // Control and unknown pieces keep their places, so a line's index is the piece's id.
        assertEquals(listOf("<blk>", "<sos/eos>", "<unk>"), lines.take(3).map { it.substringBefore('\t') })
        assertEquals(497, WakePhraseTokenizer.pieces(model).count { it.type == 1 })
        for (line in lines) {
            val (piece, score) = line.split('\t')
            assertTrue(piece.isNotEmpty() && score.toFloat().isFinite(), line)
        }
        // The pieces the tokenizer spells with are among them.
        val known = lines.map { it.substringBefore('\t') }.toSet()
        for (p in tokenizer.tokenize("turn on the kitchen")!!.split(' ')) assertTrue(p in known, p)
    }
}
