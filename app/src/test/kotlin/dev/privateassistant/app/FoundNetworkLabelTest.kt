package dev.privateassistant.app

import androidx.test.core.app.ApplicationProvider
import dev.privateassistant.app.drivers.FoundNetwork
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FoundNetworkLabelTest {
    private val res get() = ApplicationProvider.getApplicationContext<android.content.Context>().resources

    @Test
    fun distinctNamesAreShownAsTheyAre() {
        val found = listOf(FoundNetwork("Home", "AA:BB:CC:DD:EE:01", -60), FoundNetwork("Garden", "AA:BB:CC:DD:EE:02", -85))
        assertEquals(listOf("Home", "Garden"), found.map { it.label(found, res) })
    }

    @Test
    fun repeatedNamesGetSignalAndAStableShortId() {
        // Two networks whose lights advertise the same Bluetooth name: the label must tell them apart
        // and stay the same while the list re-sorts by signal.
        val found = listOf(
            FoundNetwork("Casambi network", "C4:8F:11:22:A3:F1", -58),
            FoundNetwork("Casambi network", "D0:12:34:56:07:B2", -84),
        )
        assertEquals(
            listOf("Casambi network · strong signal · A3F1", "Casambi network · weak signal · 07B2"),
            found.map { it.label(found, res) },
        )
        assertEquals("Casambi network · medium signal · 07B2", found[1].copy(rssi = -72).label(found, res))
    }
}
