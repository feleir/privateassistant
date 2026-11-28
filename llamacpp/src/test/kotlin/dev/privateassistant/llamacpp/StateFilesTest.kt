package dev.privateassistant.llamacpp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class StateFilesTest {
    private val now = StateFiles.generation("v1.1.0", "talker.gguf", 639_446_976, 1_000L, 1536)

    @Test
    fun aDifferentModelFileOrLlamaCppIsAnotherGeneration() {
        assertNotEquals(now, StateFiles.generation("b12756", "talker.gguf", 639_446_976, 1_000L, 1536))
        assertNotEquals(now, StateFiles.generation("v1.1.0", "talker.gguf", 639_446_688, 1_000L, 1536))
        assertNotEquals(now, StateFiles.generation("v1.1.0", "talker.gguf", 639_446_976, 2_000L, 1536))
        assertEquals(now, StateFiles.generation("v1.1.0", "talker.gguf", 639_446_976, 1_000L, 1536))
    }

    @Test
    fun filesOfEarlierGenerationsAreStaleAndThisOnesAreKept() {
        val reply = StateFiles.name(now, ByteArray(40) { 1 })
        val lookup = StateFiles.name(now, ByteArray(40) { 2 })
        val older = StateFiles.name(StateFiles.generation("b12756", "talker.gguf", 639_446_688, 5L, 1536), ByteArray(40) { 1 })
        val unversioned = "llama-prefix-0123456789abcdef0123456789abcdef.bin" // named before generations existed
        val leftoverTmp = "$older.tmp"
        val notOurs = "something-else.bin"
        val stale = StateFiles.stale(listOf(reply, lookup, older, unversioned, leftoverTmp, notOurs), now)
        assertEquals(setOf(older, unversioned, leftoverTmp), stale.toSet())
    }

    @Test
    fun namesStartWithThePrefixAndTheGeneration() {
        val n = StateFiles.name(now, ByteArray(40) { 7 })
        assertTrue(n.startsWith("llama-prefix-$now-"), n)
        assertTrue(n.endsWith(".bin"), n)
    }
}
