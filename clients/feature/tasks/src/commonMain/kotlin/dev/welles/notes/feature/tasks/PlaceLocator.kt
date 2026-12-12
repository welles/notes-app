package dev.welles.notes.feature.tasks

import androidx.compose.runtime.Composable

/** A position found for a place: by the device's location or by searching an address. [accuracy] in metres, if known. */
data class FoundPlace(val latitude: Double, val longitude: Double, val address: String? = null, val accuracy: Float? = null)

/** What asking for the device's location gave. */
sealed interface Located {
    data class Found(val place: FoundPlace) : Located

    /** Only an approximate location is allowed (or the fix is too vague): not good enough for a place. */
    data class Imprecise(val accuracy: Float?) : Located

    /** Refused, location off, or no fix in time. */
    data object Unavailable : Located
}

/**
 * Finding where a place is (Android: location and the system's geocoder). Not bound on the desktop: places are only
 * picked there.
 */
interface PlaceLocator {
    /**
     * A function that asks for the precise location permission if needed and returns where the device is now, with its
     * address if one is known.
     */
    @Composable
    fun rememberLocate(): suspend () -> Located

    /** Places for an address (at most a few); empty if none was found or there is no network. */
    suspend fun search(query: String): List<FoundPlace>

    companion object {
        /** A fix vaguer than this is not taken as a place (a reminder on arriving would come in the wrong spot). */
        const val MAX_ACCURACY = 100f
    }
}
