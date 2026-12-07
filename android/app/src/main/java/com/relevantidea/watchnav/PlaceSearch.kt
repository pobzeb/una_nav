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
 * Finding a destination by name or address. An address (it starts with a house
 * number) is looked up anywhere, and the results that match its number and
 * street come first, however far away. A name, or an address with no such
 * match, is looked up near you first: OpenRouteService's search (OpenStreetMap
 * names) and Android's own geocoder (Google's names, no key) within [NEAR_KM].
 * Nothing near: shorter forms of the name, then [WIDE_KM], then anywhere.
 * Results with more of the searched words come first, then the nearest.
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
        private val HOUSE_NUMBER = Regex("""^\d+[a-z]?(-\d+[a-z]?)?$""")
        private val DIRECTIONS = setOf("n", "s", "e", "w", "ne", "nw", "se", "sw", "north", "south", "east", "west")

        private fun words(text: String) = text.lowercase().split(Regex("[^a-z0-9-]+")).filter { it.isNotEmpty() }

        /**
         * The house number and street word of an address ("1220 S 24th St W" -> 1220, 24th), or
         * null when [text] does not start with a house number followed by a street.
         */
        fun addressKey(text: String): Pair<String, String>? {
            val w = words(text)
            val number = w.firstOrNull()?.takeIf { HOUSE_NUMBER.matches(it) } ?: return null
            val street = w.drop(1).firstOrNull { it !in DIRECTIONS } ?: return null
            return number to street
        }

        /**
         * The places among [places] that have the house number and street word of address
         * [text]; those with more of its other words (the town) first, then nearest to [here].
         */
        fun exactAddressMatches(text: String, places: List<Place>, here: LatLon?): List<Place> {
            val (number, street) = addressKey(text) ?: return emptyList()
            val asked = words(text).drop(1).toSet()
            return places.map { it to words(it.label).toSet() }
                .filter { (_, w) -> number in w && street in w }
                .sortedWith(compareByDescending<Pair<Place, Set<String>>> { (_, w) -> asked.count { it in w } }
                    .thenBy { (p, _) -> here?.let { distanceKm(it, p.position) } ?: 0.0 })
                .map { it.first }
        }

        /** "Cracker Barrel Old Country Store" -> "Cracker Barrel Old Country", ... "Cracker Barrel". */
        fun shorterQueries(text: String): List<String> {
            val words = text.split(Regex("""[\s,]+""")).filter { it.isNotEmpty() }
            return (words.size - 1 downTo MIN_WORDS).map { words.take(it).joinToString(" ") }
        }

        /**
         * Those with the most words of [text] first, nearest to [here] among equals. A place within
         * 150 m of an earlier one in [places] is the same place from another source and is dropped,
         * so the first source's name wins (the geocoder's: Google's).
         */
        fun bestFirst(text: String, places: List<Place>, here: LatLon?): List<Place> {
            val asked = words(text).toSet()
            return withoutDuplicates(places).sortedWith(
                compareByDescending<Place> { p -> words(p.label).toSet().count { it in asked } }
                    .thenBy { p -> here?.let { distanceKm(it, p.position) } ?: 0.0 })
        }

        /** [places] in order, less any within 150 m of an earlier one. */
        fun withoutDuplicates(places: List<Place>): List<Place> {
            val kept = ArrayList<Place>()
            for (p in places) {
                if (kept.none { distanceKm(it.position, p.position) < DUPLICATE_KM }) kept += p
            }
            return kept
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
        if (addressKey(text) != null) {
            val anywhere = geocoder(text, here, null) + ors.search(text, here)
            val exact = exactAddressMatches(text, anywhere, here)
            if (exact.isNotEmpty()) {
                val rest = anywhere.filter { it !in exact }
                return withoutDuplicates(exact + bestFirst(text, rest, here))
            }
        }
        if (here == null) return bestFirst(text, ors.search(text, null), null)
        val near = geocoder(text, here, NEAR_KM) + ors.search(text, here, NEAR_KM)
        if (near.isNotEmpty()) return bestFirst(text, near, here)
        for (q in shorterQueries(text)) {
            val r = ors.search(q, here, NEAR_KM)
            if (r.isNotEmpty()) return bestFirst(text, r, here)
        }
        val wide = ors.search(text, here, WIDE_KM)
        if (wide.isNotEmpty()) return bestFirst(text, wide, here)
        return bestFirst(text, ors.search(text, here), here)
    }

    /**
     * Android's geocoder inside a box [km] around [here], or anywhere when either is null; empty
     * if the phone has none or it fails.
     */
    private suspend fun geocoder(text: String, here: LatLon?, km: Double?): List<Place> {
        if (!Geocoder.isPresent()) return emptyList()
        val found: List<Address> = withTimeoutOrNull(GEOCODER_TIMEOUT_MS) {
            suspendCancellableCoroutine { cont ->
                try {
                    val listener = object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<Address>) { if (cont.isActive) cont.resume(addresses) }
                        override fun onError(errorMessage: String?) { if (cont.isActive) cont.resume(emptyList()) }
                    }
                    val geocoder = Geocoder(context, Locale.getDefault())
                    if (here == null || km == null) {
                        geocoder.getFromLocationName(text, GEOCODER_RESULTS, listener)
                    } else {
                        val dLat = km / KM_PER_DEGREE_LAT
                        val dLon = km / (KM_PER_DEGREE_LAT * cos(Math.toRadians(here.lat)))
                        geocoder.getFromLocationName(
                            text, GEOCODER_RESULTS, here.lat - dLat, here.lon - dLon, here.lat + dLat, here.lon + dLon, listener)
                    }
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
