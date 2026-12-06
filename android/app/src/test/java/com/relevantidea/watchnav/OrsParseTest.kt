package com.relevantidea.watchnav

import org.junit.Assert.assertEquals
import org.junit.Test

/** Responses shaped like OpenRouteService's documented GeoJSON output. */
class OrsParseTest {

    @Test
    fun routeRequestCarriesTheStartHeading() {
        val withHeading = routeRequest(LatLon(45.0, -93.0), LatLon(45.01, -92.99), 270)
        assertEquals("[[270,45],[]]", withHeading.getJSONArray("bearings").toString())
        assertEquals("[[-93,45],[-92.99,45.01]]", withHeading.getJSONArray("coordinates").toString())
        val without = routeRequest(LatLon(45.0, -93.0), LatLon(45.01, -92.99), null)
        assertEquals(false, without.has("bearings"))
    }

    private val directions = """
        {"type":"FeatureCollection","bbox":[-93.0,45.0,-92.99,45.01],
         "features":[{"bbox":[-93.0,45.0,-92.99,45.01],"type":"Feature",
           "properties":{
             "segments":[{"distance":1203.4,"duration":240.1,"steps":[
               {"distance":500.2,"duration":100,"type":11,"instruction":"Head north on Main Street","name":"Main Street","way_points":[0,2]},
               {"distance":703.2,"duration":140,"type":1,"instruction":"Turn right onto Oak Avenue","name":"Oak Avenue","way_points":[2,3]},
               {"distance":0.0,"duration":0,"type":10,"instruction":"Arrive at Oak Avenue, on the right","name":"-","way_points":[3,3]}
             ]}],
             "summary":{"distance":1203.4,"duration":240.1},
             "way_points":[0,3]},
           "geometry":{"coordinates":[[-93.0,45.0],[-93.0,45.002],[-93.0,45.0045],[-92.991,45.0045]],"type":"LineString"}}],
         "metadata":{"service":"routing"}}
    """.trimIndent()

    private val geocode = """
        {"type":"FeatureCollection","features":[
          {"type":"Feature","geometry":{"type":"Point","coordinates":[-93.2650,44.9778]},
           "properties":{"label":"Minneapolis, MN, USA"}},
          {"type":"Feature","geometry":{"type":"Point","coordinates":[-93.0900,44.9537]},
           "properties":{"label":"Saint Paul, MN, USA"}}]}
    """.trimIndent()

    @Test
    fun parsesDirections() {
        val route = parseRoute(directions)
        assertEquals(4, route.points.size)
        assertEquals(LatLon(45.0045, -92.991), route.points[3])
        assertEquals(3, route.steps.size)
        assertEquals(Step(1, 2, "Turn right onto Oak Avenue"), route.steps[1])
        assertEquals(10, route.steps[2].type)
        assertEquals(1203.4, route.distanceM, 1e-9)
    }

    @Test
    fun parsesPlaces() {
        val places = parsePlaces(geocode)
        assertEquals(2, places.size)
        assertEquals("Minneapolis, MN, USA", places[0].label)
        assertEquals(44.9778, places[0].position.lat, 1e-9)
        assertEquals(-93.2650, places[0].position.lon, 1e-9)
    }

    @Test
    fun encodedDirectionsMatchTheWatchFormat() {
        val text = WatchFiles.encodeRoute(7, parseRoute(directions), Profile.WALK, Units.METRIC)
        val lines = text.trimEnd('\n').split('\n')
        // The middle point of the straight first stretch is simplified away,
        // so the steps are renumbered onto the three points that remain.
        assertEquals("NAVROUTE 1 7 walk metric 1203 3 3", lines[0])
        assertEquals("S 1 1 Turn right onto Oak Avenue", lines[5])
        assertEquals("S 10 2 Arrive at Oak Avenue, on the right", lines[6])
    }
}
