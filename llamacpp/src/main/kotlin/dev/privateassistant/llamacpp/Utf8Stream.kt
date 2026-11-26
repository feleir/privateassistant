package dev.privateassistant.llamacpp

import java.io.ByteArrayOutputStream

/**
 * Turns token pieces (UTF-8 bytes that may split a character) into text as soon as each character is complete,
 * so streamed words never show a broken character.
 */
class Utf8Stream {
    private val pending = ByteArrayOutputStream()

    /** Adds [bytes] and returns the text completed by them (possibly empty). */
    fun push(bytes: ByteArray): String {
        pending.write(bytes)
        val all = pending.toByteArray()
        val end = completeLength(all)
        pending.reset()
        pending.write(all, end, all.size - end)
        return String(all, 0, end, Charsets.UTF_8)
    }

    /** Whatever is left (an incomplete character becomes U+FFFD). */
    fun flush(): String {
        val rest = pending.toByteArray()
        pending.reset()
        return String(rest, Charsets.UTF_8)
    }

    private fun completeLength(b: ByteArray): Int {
        // Walk back over at most 3 continuation bytes to the last lead byte; keep it back if its character is cut.
        var i = b.size - 1
        var back = 0
        while (i >= 0 && back < 3 && (b[i].toInt() and 0xC0) == 0x80) {
            i--
            back++
        }
        if (i < 0) return b.size
        val lead = b[i].toInt() and 0xFF
        val need = when {
            lead < 0x80 -> 1
            lead shr 5 == 0x6 -> 2
            lead shr 4 == 0xE -> 3
            lead shr 3 == 0x1E -> 4
            else -> 1 // invalid lead: let the decoder replace it
        }
        return if (b.size - i >= need) b.size else i
    }
}
