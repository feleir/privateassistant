package dev.privateassistant.androidtv

import dev.privateassistant.androidtv.FakeTv.Companion.await
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Search on the TV" over the remote protocol only ([typeIntoSearch]; docs/TV.md), against the fake TV: SEARCH, then a
 * text field reported focused, then the words, then Enter; and nothing typed when no field opens in time.
 */
class TextSearchTest {
    private val tv = FakeTv()
    private val remote = AndroidTvRemote(
        host = tv.host,
        certificateStore = InMemoryCertificateStore(TestCerts.client),
        clientName = "unit test client",
        config = AndroidTvConfig(apiPort = tv.apiPort, pairPort = tv.pairPort),
    )

    /** Short pauses: the fake TV answers at once. */
    private val quick = TextSearchTiming(fieldTimeoutMillis = 3_000, beforeTypingMillis = 10, beforeEnterMillis = 10)

    @AfterTest
    fun tearDown() {
        remote.close()
        tv.close()
    }

    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private suspend fun connected() {
        tv.pair(TestCerts.client)
        remote.connect()
        // The key inject at the start names the launcher and its field: the client has its counters.
        withTimeout(10_000) { remote.currentApp.first { it == tv.currentApp } }
    }

    private fun keys(): List<Int> = generateSequence { tv.keys.poll(200, TimeUnit.MILLISECONDS) }.map { it.keyCode }.toList()

    @Test
    fun searchThenTheFocusedFieldThenTheWordsThenEnter() = test {
        connected()
        val fieldsBefore = remote.textFieldsFocused.value
        assertTrue(remote.typeIntoSearch("the bear", quick))

        assertEquals(KeyCode.SEARCH.code, tv.keys.await().keyCode)
        val edit = tv.textEdits.await()
        // Typed into the field the show request named.
        assertEquals(3 to 5, edit.imeCounter to edit.fieldCounter)
        assertEquals("the bear", edit.editInfo.single().textFieldStatus?.value)
        assertEquals(KeyCode.ENTER.code, tv.keys.await().keyCode)
        assertTrue(remote.textFieldsFocused.value > fieldsBefore)
        assertTrue(keys().isEmpty(), "nothing else was pressed")
    }

    @Test
    fun aKeyInjectNamingANewFieldCountsAsAFocusedField() = test {
        tv.searchOpens = FakeTv.SearchOpens.KEY_INJECT
        connected()
        assertTrue(remote.typeIntoSearch("the bear", quick))
        assertEquals(listOf(KeyCode.SEARCH.code, KeyCode.ENTER.code), listOf(tv.keys.await().keyCode, tv.keys.await().keyCode))
        assertEquals(5, tv.textEdits.await().fieldCounter)
        withTimeout(10_000) { remote.currentApp.first { it == "com.google.android.katniss" } }
    }

    @Test
    fun noFocusedFieldInTimeTypesNothing() = test {
        tv.searchOpens = FakeTv.SearchOpens.NOTHING
        connected()
        val started = System.nanoTime()
        assertFalse(remote.typeIntoSearch("the bear", quick.copy(fieldTimeoutMillis = 500)))
        assertTrue((System.nanoTime() - started) / 1_000_000 >= 500, "waited for the field")

        assertEquals(KeyCode.SEARCH.code, tv.keys.await().keyCode)
        assertTrue(keys().isEmpty(), "no Enter")
        assertNull(tv.textEdits.poll(300, TimeUnit.MILLISECONDS), "no text")
    }

    @Test
    fun aFieldReportedBeforeSearchDoesNotCount() = test {
        connected()
        // A field focused earlier (the connection's first key inject named one) is not the search box.
        assertTrue(remote.textFieldsFocused.value >= 1)
        tv.searchOpens = FakeTv.SearchOpens.NOTHING
        assertFalse(remote.typeIntoSearch("the bear", quick.copy(fieldTimeoutMillis = 300)))
    }

    @Test
    fun withoutAConnectionNothingIsSent() = test {
        kotlin.test.assertFailsWith<ConnectionClosedException> { remote.typeIntoSearch("the bear", quick) }
    }
}
