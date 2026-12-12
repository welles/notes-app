package dev.welles.notes.feature.tasks

import androidx.compose.runtime.Composable

/** A position found for a place: by the device's location or by searching an address. */
data class FoundPlace(val latitude: Double, val longitude: Double, val address: String? = null)

/**
 * Finding where a place is (Android: location and the system's geocoder). Not bound on the desktop: places are only
 * picked there.
 */
interface PlaceLocator {
    /**
     * A function that asks for the location permission if needed and returns where the device is now, with its address
     * if one is known; null if refused or not available.
     */
    @Composable
    fun rememberLocate(): suspend () -> FoundPlace?

    /** Places for an address (at most a few); empty if none was found or there is no network. */
    suspend fun search(query: String): List<FoundPlace>
}
