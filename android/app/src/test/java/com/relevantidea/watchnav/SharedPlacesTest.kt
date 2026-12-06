package com.relevantidea.watchnav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SharedPlacesTest {

    @Test
    fun googleMapsShareText() {
        val p = SharedPlaces.fromSharedText(
            "Riverside Regional Airport\n100 Airport Rd, Riverside, ST 00000\nhttps://maps.app.goo.gl/AbC123xyz", null,
        )!!
        assertEquals("Riverside Regional Airport", p.label)
        assertNull(p.position)   // a short link: expanded later
        assertEquals("https://maps.app.goo.gl/AbC123xyz", p.link)
        assertEquals("Riverside Regional Airport, 100 Airport Rd, Riverside, ST 00000", p.searchText)
    }

    @Test
    fun shareTextWithAFullLink() {
        val p = SharedPlaces.fromSharedText(
            "Central Park https://www.google.com/maps/place/Central+Park/@46.87,-98.49,17z/data=!4m6!3m5!1s0x0:0x0!8m2!3d46.8708!4d-98.4963", null,
        )!!
        assertEquals("Central Park", p.label)
        assertEquals(LatLon(46.8708, -98.4963), p.position)
    }

    @Test
    fun placePinBeatsTheViewport() {
        val url = "https://www.google.com/maps/place/Riverside,+ST/@46.87,-98.5,13z/data=!3m1!4b1!4m6!3m5!1s0x0:0x0!8m2!3d46.8721284!4d-98.4940314!16s"
        assertEquals(LatLon(46.8721284, -98.4940314), SharedPlaces.coordinatesFromUrl(url))
        assertEquals("Riverside, ST", SharedPlaces.fromLink(url, null)!!.label)
    }

    @Test
    fun coordinatesInParameters() {
        assertEquals(LatLon(45.75, -93.03), SharedPlaces.coordinatesFromUrl("https://maps.google.com/?q=45.75,-93.03"))
        assertEquals(LatLon(46.1, -98.7),
            SharedPlaces.coordinatesFromUrl("https://www.google.com/maps/dir/?api=1&destination=46.1%2C-98.7&travelmode=walking"))
        assertEquals(LatLon(46.9, -98.6), SharedPlaces.coordinatesFromUrl("https://www.google.com/maps/@46.9,-98.6,15z"))
        assertNull(SharedPlaces.coordinatesFromUrl("https://www.google.com/maps?q=1901+Terminal+Cir"))
        assertEquals("1901 Terminal Cir", SharedPlaces.searchTextFromUrl("https://www.google.com/maps?q=1901+Terminal+Cir"))
    }

    @Test
    fun geoUris() {
        assertEquals(LatLon(46.87, -98.5), SharedPlaces.fromGeoUri("geo:46.87,-98.5")!!.position)
        val labelled = SharedPlaces.fromGeoUri("geo:0,0?q=46.8,-98.5(Home)")!!
        assertEquals(LatLon(46.8, -98.5), labelled.position)
        assertEquals("Home", labelled.label)
        val address = SharedPlaces.fromGeoUri("geo:0,0?q=1600+Amphitheatre+Pkwy")!!
        assertNull(address.position)
        assertEquals("1600 Amphitheatre Pkwy", address.searchText)
        assertNull(SharedPlaces.fromGeoUri("geo:0,0"))
    }

    @Test
    fun otherSharedText() {
        val p = SharedPlaces.fromSharedText("Meet here https://example.com/x", null)!!
        assertNull(p.link)                       // not a Google Maps link: never fetched
        assertEquals("Meet here", p.searchText)
        assertEquals(LatLon(45.75, -93.03), SharedPlaces.fromSharedText("45.75, -93.03", null)!!.position)
        assertNull(SharedPlaces.fromSharedText("   ", null))
    }

    @Test
    fun intents() {
        assertEquals(LatLon(1.5, 2.5), SharedPlaces.fromIntent("android.intent.action.VIEW", "geo:1.5,2.5", null, null)!!.position)
        assertEquals(LatLon(45.75, -93.03),
            SharedPlaces.fromIntent("android.intent.action.VIEW", "https://maps.google.com/?q=45.75,-93.03", null, null)!!.position)
        assertEquals("Cafe", SharedPlaces.fromIntent("android.intent.action.SEND", null, "Cafe\nhttps://maps.app.goo.gl/x", null)!!.label)
        assertNull(SharedPlaces.fromIntent("android.intent.action.MAIN", null, null, null))
        assertNull(SharedPlaces.fromIntent("android.intent.action.VIEW", "https://example.com/maps", null, null))
    }
}
