package dev.privateassistant.llamacpp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class Utf8StreamTest {
    @Test
    fun holdsBackACutCharacterUntilItIsComplete() {
        val text = "a é 20 °C 🍳"
        val s = Utf8Stream()
        val out = StringBuilder()
        for (b in text.toByteArray(Charsets.UTF_8)) {
            val piece = s.push(byteArrayOf(b))
            assertFalse('�' in piece, "broken character in '$piece'")
            out.append(piece)
        }
        out.append(s.flush())
        assertEquals(text, out.toString())
    }

    @Test
    fun wholePiecesPassStraightThrough() {
        val s = Utf8Stream()
        assertEquals("The kitchen", s.push("The kitchen".toByteArray()))
        assertEquals(" is off.", s.push(" is off.".toByteArray()))
        assertEquals("", s.flush())
    }
}
