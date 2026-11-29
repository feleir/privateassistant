package dev.privateassistant.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a network counts as back (NetworkWatch's callback): once per validated default, not for each later change. */
class NetworkWatchTest {
    @Test
    fun aNetworkIsBackOnceWhenItIsValidated() {
        val default = ValidatedDefault<String>()
        assertFalse("not validated yet", default.onCapabilities("wifi", isValidated = false))
        assertTrue(default.onCapabilities("wifi", isValidated = true))
        assertFalse("a later change to the same network", default.onCapabilities("wifi", isValidated = true))
    }

    @Test
    fun losingValidationOrTheNetworkLetsItCountAgain() {
        val default = ValidatedDefault<String>()
        default.onCapabilities("wifi", isValidated = true)
        assertFalse(default.onCapabilities("wifi", isValidated = false))
        assertTrue("validated again", default.onCapabilities("wifi", isValidated = true))

        default.onLost("wifi")
        assertTrue("back after it was lost", default.onCapabilities("wifi", isValidated = true))
    }

    @Test
    fun anotherNetworkIsBackAtOnce() {
        val default = ValidatedDefault<String>()
        default.onCapabilities("wifi", isValidated = true)
        assertTrue(default.onCapabilities("ethernet", isValidated = true))
        default.onLost("wifi")
        assertFalse("losing the old one changes nothing", default.onCapabilities("ethernet", isValidated = true))
    }
}
