package dev.stillday.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import dev.stillday.domain.SavedLocation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

internal data class LocationFix(val point: SavedLocation, val accuracyMetres: Double)

internal fun hasPreciseLocation(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

@SuppressLint("MissingPermission") // Permission is checked here and revocation is handled when starting each request.
internal suspend fun currentLocation(context: Context): LocationFix? {
    if (!hasPreciseLocation(context)) return null
    val manager = context.getSystemService(LocationManager::class.java) ?: return null
    val providers = manager.getProviders(true).filter { it in setOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER) }
    val results = Channel<Location?>(Channel.UNLIMITED)
    val requests = providers.map { provider ->
        CancellationSignal().also { request ->
            try {
                LocationManagerCompat.getCurrentLocation(manager, provider, request, ContextCompat.getMainExecutor(context)) {
                    results.trySend(it)
                }
            } catch (_: IllegalArgumentException) {
                results.trySend(null)
            } catch (_: SecurityException) {
                results.trySend(null)
            }
        }
    }
    var best: Location? = null
    try {
        withTimeoutOrNull(10_000) {
            repeat(requests.size) {
                val fix = results.receive()?.takeIf { it.hasAccuracy() } ?: return@repeat
                if (fix.accuracy < (best?.accuracy ?: Float.POSITIVE_INFINITY)) best = fix
                if (fix.accuracy <= 50) return@withTimeoutOrNull
            }
        }
    } finally {
        requests.forEach { it.cancel() }
        results.close()
    }
    return best?.let { LocationFix(SavedLocation(it.latitude, it.longitude), it.accuracy.toDouble()) }
}
