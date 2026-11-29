package dev.privateassistant.androidtv

import dev.privateassistant.androidtv.FakeTv.Companion.await
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [AndroidTvRemote.textFieldsFocused] and typing into the field it reports, against the fake TV: what the on-device
 * search probe (`app/src/androidTest/.../TvSearchProbe.kt`, docs/TV.md "Search probe") reads after a key to tell whether
 * a text box opened. The app's own search sends YouTube's link instead and types nothing (docs/TV.md, "Search on the TV").
 */
class TextFieldsFocusedTest {
    private val tv = FakeTv()
    private val remote = AndroidTvRemote(
        host = tv.host,
        certificateStore = InMemoryCertificateStore(TestCerts.client),
        clientName = "unit test client",
        config = AndroidTvConfig(apiPort = tv.apiPort, pairPort = tv.pairPort),
    )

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

    /** Presses SEARCH and waits up to [millis] for a field to be reported after it; the new count, or null. */
    private suspend fun searchAndWait(millis: Long): Long? {
        val before = remote.textFieldsFocused.value
        remote.sendKey(KeyCode.SEARCH)
        return withTimeoutOrNull(millis) { remote.textFieldsFocused.first { it > before } }
    }

    @Test
    fun aShowRequestCountsAsAFocusedFieldAndTextGoesIntoIt() = test {
        connected()
        val before = remote.textFieldsFocused.value
        assertEquals(before + 1, searchAndWait(3_000))
        assertEquals(KeyCode.SEARCH.code, tv.keys.await().keyCode)

        remote.sendText("the bear")
        val edit = tv.textEdits.await()
        // Typed into the field the show request named.
        assertEquals(3 to 5, edit.imeCounter to edit.fieldCounter)
        assertEquals("the bear", edit.editInfo.single().textFieldStatus?.value)
    }

    @Test
    fun aKeyInjectNamingANewFieldCountsAsAFocusedField() = test {
        tv.searchOpens = FakeTv.SearchOpens.KEY_INJECT
        connected()
        assertTrue(searchAndWait(3_000) != null)
        withTimeout(10_000) { remote.currentApp.first { it == "com.google.android.katniss" } }
        remote.sendText("the bear")
        assertEquals(5, tv.textEdits.await().fieldCounter)
    }

    @Test
    fun nothingThatTakesTextIsNotCounted() = test {
        // The household's box: SEARCH opens the Assistant, which asks for no keyboard (29 November 2026).
        tv.searchOpens = FakeTv.SearchOpens.NOTHING
        connected()
        // A field focused earlier (the connection's first key inject named one) does not count as a new one.
        assertTrue(remote.textFieldsFocused.value >= 1)
        assertNull(searchAndWait(500))
    }
}
