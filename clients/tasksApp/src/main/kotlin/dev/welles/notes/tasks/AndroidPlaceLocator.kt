package dev.welles.notes.tasks

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import dev.welles.notes.feature.tasks.FoundPlace
import dev.welles.notes.feature.tasks.Located
import dev.welles.notes.feature.tasks.PlaceLocator
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Where a place is, on Android: the device's current location (asks for the location permission when needed, platform
 * location, no Play services) and the system's geocoder for addresses (needs network; may be missing on some devices).
 */
class AndroidPlaceLocator(private val context: Context) : PlaceLocator {
    @Composable
    override fun rememberLocate(): suspend () -> Located {
        // One request at a time: the answer of the permission dialog completes the waiting one.
        val pending = remember { arrayOfNulls<CompletableDeferred<Boolean>>(1) }
        val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            pending[0]?.complete(granted.values.any { it })
        }
        return remember(launcher) {
            suspend {
                if (!precise()) {
                    val answer = CompletableDeferred<Boolean>().also { pending[0] = it }
                    launcher.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    answer.await()
                }
                when {
                    precise() -> when (val fix = current()) {
                        null -> Located.Unavailable
                        // Too vague for a place a reminder can rely on (a network fix, an old one).
                        else -> if (fix.hasAccuracy() && fix.accuracy > PlaceLocator.MAX_ACCURACY) Located.Imprecise(fix.accuracy)
                            else Located.Found(FoundPlace(fix.latitude, fix.longitude, address(fix), fix.takeIf { it.hasAccuracy() }?.accuracy))
                    }
                    // "Ungefähr" in the permission dialog: the system shifts the position by up to a few kilometres.
                    approximate() -> Located.Imprecise(null)
                    else -> Located.Unavailable
                }
            }
        }
    }

    override suspend fun search(query: String): List<FoundPlace> {
        if (!Geocoder.isPresent()) return emptyList()
        val found = withTimeoutOrNull(15_000) {
            suspendCancellableCoroutine { c ->
                Geocoder(context, Locale.GERMANY).getFromLocationName(query, 5, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) = c.resume(addresses.toList())
                    override fun onError(errorMessage: String?) = c.resume(emptyList())
                })
            }
        }
        return found.orEmpty().filter { it.hasLatitude() && it.hasLongitude() }.map { FoundPlace(it.latitude, it.longitude, it.line()) }
    }

    private fun precise() = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun approximate() =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** A fresh fix (at most 30 s), else the last known one of the last minute. */
    @Suppress("MissingPermission") // checked by the caller
    private suspend fun current(): Location? {
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) } ?: return null
        val fresh = withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine { c ->
                val cancel = android.os.CancellationSignal()
                c.invokeOnCancellation { cancel.cancel() }
                manager.getCurrentLocation(provider, cancel, context.mainExecutor) { c.resume(it) }
            }
        }
        return fresh ?: manager.getLastKnownLocation(provider)?.takeIf { System.currentTimeMillis() - it.time < 60_000 }
    }

    /** The address of a position, for display; null without a geocoder or network. */
    private suspend fun address(location: Location): String? {
        if (!Geocoder.isPresent()) return null
        return withTimeoutOrNull(10_000) {
            suspendCancellableCoroutine { c ->
                Geocoder(context, Locale.GERMANY).getFromLocation(location.latitude, location.longitude, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) = c.resume(addresses.firstOrNull()?.line())
                    override fun onError(errorMessage: String?) = c.resume(null)
                })
            }
        }
    }

    private fun Address.line(): String? = getAddressLine(0) ?: listOfNotNull(thoroughfare, subThoroughfare, locality).joinToString(" ").ifBlank { null }
}
