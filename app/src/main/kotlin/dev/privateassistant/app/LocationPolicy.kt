package dev.privateassistant.app

import dev.privateassistant.app.data.LocationDetector
import dev.privateassistant.app.data.SettingsStore
import dev.privateassistant.core.i18n.Say
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Sets the weather location automatically ([detectLocation]): on first start (after the welcome screen) and again
 * once location permission is granted. A place the user typed, or one measured by the tablet, is never replaced by a
 * time-zone guess ([shouldReplace]).
 *
 * @param hasPermission whether the approximate-location permission is granted ([LocationDetector.hasPermission]).
 * @param detect where the tablet is ([LocationDetector.detect]): measured, or guessed from the time zone.
 * @param report shows a short problem to the user: only when a forced search finds nothing.
 */
class LocationPolicy(
    private val settings: SettingsStore,
    private val hasPermission: () -> Boolean,
    private val detect: suspend () -> LocationDetector.Result?,
    private val scope: CoroutineScope,
    private val report: (String) -> Unit,
) {
    /**
     * Looks for the tablet's place when there is none yet, or when an approximate one can be improved now that
     * permission is granted; a place the user typed is never overwritten unless [force] is set.
     */
    fun detectLocation(force: Boolean = false) {
        val current = settings.value
        val unset = current.home.latitude == null
        val canImprove = current.locationApproximate && hasPermission()
        if (!shouldLook(force, unset, canImprove)) return
        scope.launch {
            val found = detect()
            if (found == null) {
                if (force) report(Say.Shown.locationUnknown())
                return@launch
            }
            if (!shouldReplace(unset, settings.value.locationApproximate, found)) return@launch
            settings.update {
                it.copy(
                    home = it.home.copy(locationName = found.place.name, latitude = found.place.latitude, longitude = found.place.longitude),
                    locationApproximate = found.approximate,
                )
            }
        }
    }

    companion object {
        /** Whether to look at all: asked to, no place yet, or an approximate place that permission can now improve. */
        fun shouldLook(force: Boolean, unset: Boolean, canImprove: Boolean): Boolean = force || unset || canImprove

        /**
         * Whether [found] replaces the saved place: always when there was none ([unset]) or the saved one is itself
         * approximate ([currentApproximate]); a time-zone guess never replaces a measured or typed place.
         */
        fun shouldReplace(unset: Boolean, currentApproximate: Boolean, found: LocationDetector.Result): Boolean =
            !(found.approximate && !unset && !currentApproximate)
    }
}
