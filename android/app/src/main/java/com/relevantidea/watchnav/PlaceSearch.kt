package com.relevantidea.watchnav

import android.content.Context
import android.location.Address
import android.location.Geocoder
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finding a destination by name or address, near you first: OpenRouteService's
 * search (OpenStreetMap names) and Android's own geocoder (Google's names, no
 * key) within [NEAR_KM]. Nothing near: shorter forms of the name, then
 * [WIDE_KM], then anywhere. Results are nearest first.
 */
class PlaceSearch(private val context: Context, private val ors: OrsClient) {

    companion object {
        const val NEAR_KM = 50.0
        const val WIDE_KM = 300.0
        private const val GEOCODER_RESULTS = 5
        private const val GEOCODER_TIMEOUT_MS = 10_000L
        private const val DUPLICATE_KM = 0.15
        private const val MIN_WORDS = 2
        private const val EARTH_RADIUS_KM = 6371.0
        private const val KM_PER_DEGREE_LAT = 111.195

        /** "Cracker Barrel Old Country Store" -> "Cracker Barrel Old Country", ... "Cracker Barrel". */
        fun shorterQueries(text: String): List<String> {
            val words = text.split(Regex("""[\s,]+""")).filter { it.isNotEmpty() }
            return (words.size - 1 downTo MIN_WORDS).map { words.take(it).joinToString(" ") }
        }

        /**
         * Nearest first. A place within 150 m of an earlier one in [places] is the same place from
         * another source and is dropped, so the first source's name wins (the geocoder's: Google's).
         */
        fun nearestFirst(places: List<Place>, here: LatLon): List<Place> {
            val kept = ArrayList<Place>()
            for (p in places) {
                if (kept.none { distanceKm(it.position, p.position) < DUPLICATE_KM }) kept += p
            }
            return kept.sortedBy { distanceKm(here, it.position) }
        }

        /** Great-circle distance. */
        fun distanceKm(a: LatLon, b: LatLon): Double {
            val dLat = Math.toRadians(b.lat - a.lat)
            val dLon = Math.toRadians(b.lon - a.lon)
            val h = sin(dLat / 2) * sin(dLat / 2) +
                cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLon / 2) * sin(dLon / 2)
            return 2 * EARTH_RADIUS_KM * asin(sqrt(h))
        }
    }

    suspend fun search(text: String, here: LatLon?): List<Place> {
        if (here == null) return ors.search(text, null)
        val near = geocoder(text, here, NEAR_KM) + ors.search(text, here, NEAR_KM)
        if (near.isNotEmpty()) return nearestFirst(near, here)
        for (q in shorterQueries(text)) {
            val r = ors.search(q, here, NEAR_KM)
            if (r.isNotEmpty()) return nearestFirst(r, here)
        }
        val wide = ors.search(text, here, WIDE_KM)
        if (wide.isNotEmpty()) return nearestFirst(wide, here)
        return nearestFirst(ors.search(text, here), here)
    }

    /** Android's geocoder inside a box around [here]; empty if the phone has none or it fails. */
    private suspend fun geocoder(text: String, here: LatLon, km: Double): List<Place> {
        if (!Geocoder.isPresent()) return emptyList()
        val dLat = km / KM_PER_DEGREE_LAT
        val dLon = km / (KM_PER_DEGREE_LAT * cos(Math.toRadians(here.lat)))
        val found: List<Address> = withTimeoutOrNull(GEOCODER_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                try {
                    Geocoder(context, Locale.getDefault()).getFromLocationName(
                        text, GEOCODER_RESULTS, here.lat - dLat, here.lon - dLon, here.lat + dLat, here.lon + dLon,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) { if (cont.isActive) cont.resume(addresses) }
                            override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(emptyList()) }
                        },
                    )
                } catch (e: Exception) {
                    if (cont.isActive) cont.resume(emptyList())
                }
            }
        } ?: emptyList()
        return found.filter { it.hasLatitude() && it.hasLongitude() }.map { a ->
            val line = a.getAddressLine(0).orEmpty()
            val name = a.featureName?.takeIf { f -> f.isNotBlank() && !f.all { it.isDigit() } && !line.startsWith(f) }
            Place(listOfNotNull(name, line.ifEmpty { null }).joinToString(", ").ifEmpty { text }, LatLon(a.latitude, a.longitude))
        }
    }
}
