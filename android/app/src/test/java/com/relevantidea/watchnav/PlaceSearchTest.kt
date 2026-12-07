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
    fun nearestFirstAmongEqualMatchesWithoutDuplicates() {
        val here = LatLon(45.756, -93.037)
        val far = Place("Goodlettsville, TN", LatLon(36.32, -86.71))
        val near = Place("Cracker Barrel, Riverside (OSM)", LatLon(45.7472, -93.0590))
        val sameNear = Place("Cracker Barrel Old Country Store, Riverside (Google)", LatLon(45.7475, -93.0588))
        val mid = Place("Lakeside", LatLon(46.87, -98.5))
        val r = PlaceSearch.bestFirst("Store", listOf(far, mid, near, sameNear), here)
        assertEquals(listOf(near, mid, far), r)
    }

    @Test
    fun moreMatchingWordsFirst() {
        val here = LatLon(45.756, -93.037)
        val orchardHomes = Place("Orchard Homes, Riverside", LatLon(45.756, -93.040))
        val homeDepot = Place("The Home Depot, Riverside", LatLon(45.80, -93.10))
        val homeResource = Place("Home Resource, Riverside", LatLon(45.76, -93.05))
        val theDepot = Place("The Depot, Riverside", LatLon(45.77, -93.06))
        val r = PlaceSearch.bestFirst("Home Depot", listOf(orchardHomes, homeDepot, homeResource, theDepot), here)
        assertEquals(listOf(homeDepot, homeResource, theDepot, orchardHomes), r)
    }

    @Test
    fun addressesStartWithAHouseNumber() {
        assertEquals("1220" to "24th", PlaceSearch.addressKey("1220 S 24th St W, Riverside"))
        assertEquals("42b" to "elm", PlaceSearch.addressKey("42B Elm Street"))
        assertEquals(null, PlaceSearch.addressKey("Home Depot"))
        assertEquals(null, PlaceSearch.addressKey("Walmart 55344"))
        assertEquals(null, PlaceSearch.addressKey("1220"))
    }

    @Test
    fun exactAddressFirstHoweverFar() {
        val here = LatLon(45.756, -93.037)
        val nearSimilar = Place("1200 S 24th St W, Riverside", LatLon(45.75, -93.04))
        val farOtherTown = Place("1220 South 24th Street West, Lakeside", LatLon(46.87, -98.5))
        val farExact = Place("1220 S 24th St W, Hilltown, ND", LatLon(46.80, -100.78))
        val places = listOf(nearSimilar, farOtherTown, farExact)
        assertEquals(listOf(farExact, farOtherTown),
            PlaceSearch.exactAddressMatches("1220 S 24th St W, Hilltown", places, here))
        // No town given: the nearest of the exact matches first.
        assertEquals(listOf(farOtherTown, farExact),
            PlaceSearch.exactAddressMatches("1220 24th", places, here))
        assertEquals(emptyList<Place>(), PlaceSearch.exactAddressMatches("Home Depot", places, here))
    }

    @Test
    fun distances() {
        assertEquals(0.0, PlaceSearch.distanceKm(LatLon(1.0, 2.0), LatLon(1.0, 2.0)), 1e-9)
        assertEquals(111.2, PlaceSearch.distanceKm(LatLon(45.0, -92.5), LatLon(46.0, -92.5)), 0.1)
    }
}
