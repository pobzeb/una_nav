package com.relevantidea.watchnav

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaceSearchTest {
    @Test
    fun shorterQueriesKeepAtLeastTwoWords() {
        assertEquals(listOf("Cracker Barrel Old Country", "Cracker Barrel Old", "Cracker Barrel"),
            PlaceSearch.shorterQueries("Cracker Barrel Old Country Store"))
        assertEquals(emptyList<String>(), PlaceSearch.shorterQueries("Costco Wholesale"))
        assertEquals(listOf("1220 S 24th St W", "1220 S 24th St", "1220 S 24th", "1220 S"),
            PlaceSearch.shorterQueries("1220 S 24th St W, Riverside"))
    }

    @Test
    fun nearestFirstWithoutDuplicates() {
        val here = LatLon(45.756, -93.037)
        val far = Place("Goodlettsville, TN", LatLon(36.32, -86.71))
        val near = Place("Cracker Barrel, Riverside (OSM)", LatLon(45.7472, -93.0590))
        val sameNear = Place("Cracker Barrel Old Country Store, Riverside (Google)", LatLon(45.7475, -93.0588))
        val mid = Place("Lakeside", LatLon(46.87, -98.5))
        val r = PlaceSearch.nearestFirst(listOf(far, mid, near, sameNear), here)
        assertEquals(listOf(near, mid, far), r)
    }

    @Test
    fun distances() {
        assertEquals(0.0, PlaceSearch.distanceKm(LatLon(1.0, 2.0), LatLon(1.0, 2.0)), 1e-9)
        assertEquals(111.2, PlaceSearch.distanceKm(LatLon(45.0, -92.5), LatLon(46.0, -92.5)), 0.1)
    }
}
