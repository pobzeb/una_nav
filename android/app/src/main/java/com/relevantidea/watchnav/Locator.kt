package com.relevantidea.watchnav

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** Where the phone is, and which way it is moving (degrees from north) if it is. */
data class Fix(val position: LatLon, val headingDeg: Int?)

/** Where the phone is now: a fresh fix if one comes within 20 s, else the last known one. */
object Locator {
    private const val TIMEOUT_MS = 20_000L
    /** Slower than this the GPS bearing means little (standing, or walking about). */
    private const val MOVING_MPS = 2.0f

    fun hasPermission(context: Context) =
        context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    suspend fun current(context: Context): LatLon? = currentFix(context)?.position

    /** Position and, while moving, heading. */
    @Suppress("MissingPermission") // checked by hasPermission
    suspend fun currentFix(context: Context): Fix? {
        if (!hasPermission(context)) return null
        val lm = context.getSystemService(LocationManager::class.java) ?: return null
        val provider = listOf(LocationManager.FUSED_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { lm.isProviderEnabled(it) } ?: return null
        val fresh: Location? = withTimeoutOrNull(TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                lm.getCurrentLocation(provider, null, context.mainExecutor) { cont.resume(it) }
            }
        }
        val loc = fresh ?: lm.getLastKnownLocation(provider) ?: return null
        val moving = fresh != null && loc.hasBearing() && loc.hasSpeed() && loc.speed >= MOVING_MPS
        return Fix(LatLon(loc.latitude, loc.longitude), if (moving) Math.round(loc.bearing) % 360 else null)
    }
}
