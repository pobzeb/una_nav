package com.relevantidea.watchnav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchFilesTest {

    /** A straight line north, a point every ~1 m, with a turn in the middle. */
    private fun denseRoute(points: Int): Route {
        val pts = (0 until points).map { LatLon(45.0 + it * 0.000009, -93.0 + (if (it > points / 2) 0.000001 else 0.0)) }
        val steps = listOf(
            Step(11, 0, "Head north"),
            Step(1, points / 2, "Turn right"),
            Step(10, points - 1, "Arrive"),
        )
        return Route(pts, steps, points.toDouble())
    }

    @Test
    fun encodesHeaderPointsStepsAndEnd() {
        val route = Route(
            listOf(LatLon(45.0, -93.0), LatLon(45.001, -93.0), LatLon(45.001, -92.999)),
            listOf(Step(11, 0, "Head north on Main St"), Step(1, 1, "Turn right onto Oak Ave"), Step(10, 2, "Arrive")),
            190.4,
        )
        val text = WatchFiles.encodeRoute(42, route, Profile.CYCLE, Units.IMPERIAL)
        val lines = text.trimEnd('\n').split('\n')
        assertEquals("NAVROUTE 1 42 cycle imperial 190 3 3", lines[0])
        assertEquals("P 45000000 -93000000", lines[1])
        assertEquals("P 45001000 -92999000", lines[3])
        assertEquals("S 1 1 Turn right onto Oak Ave", lines[5])
        assertEquals("END 42", lines.last())
        assertTrue(text.endsWith("\n"))
    }

    @Test
    fun simplifiesLongLinesButKeepsManeuverPoints() {
        val route = denseRoute(5000)
        val fitted = WatchFiles.fitToWatch(route)
        assertTrue("points ${fitted.points.size}", fitted.points.size <= WatchFiles.MAX_POINTS)
        // Each step still points at the same place.
        for ((orig, kept) in route.steps.zip(fitted.steps)) {
            assertEquals(route.points[orig.pointIndex], fitted.points[kept.pointIndex])
        }
        assertEquals(route.points.first(), fitted.points.first())
        assertEquals(route.points.last(), fitted.points.last())
    }

    @Test
    fun keepsCornersOfAnLShape() {
        val pts = (0..10).map { LatLon(45.0 + it * 0.0001, -93.0) } + (1..10).map { LatLon(45.001, -93.0 + it * 0.0001) }
        val route = Route(pts, listOf(Step(11, 0, "Go"), Step(10, 20, "Arrive")), 1000.0)
        val fitted = WatchFiles.fitToWatch(route)
        // Straight runs collapse, but the corner (not a maneuver here) is kept.
        assertEquals(listOf(pts[0], pts[10], pts[20]), fitted.points)
        assertEquals(2, fitted.steps[1].pointIndex)
    }

    @Test
    fun textIsAsciiAndShort() {
        assertEquals("Turn right onto Cafe Strasse", WatchFiles.asciiText("Turn right onto Café Strasse"))
        assertEquals("Keep left ? exit", WatchFiles.asciiText("Keep left → exit"))
        assertEquals("a b", WatchFiles.asciiText("a\nb"))
        assertEquals(WatchFiles.MAX_TEXT, WatchFiles.asciiText("x".repeat(200)).length)
    }

    @Test
    fun noRouteFile() {
        assertEquals("NAVROUTE 1 9 none metric 0 0 0\nEND 9\n", WatchFiles.encodeNoRoute(9, Units.METRIC))
    }

    @Test
    fun parsesStatus() {
        val s = WatchFiles.parseStatus("NAVSTATUS 1 42 off 3 45004921 -92997467\n")!!
        assertEquals(42L, s.routeId)
        assertEquals(WatchState.OFF, s.state)
        assertEquals(3, s.step)
        assertEquals(45.004921, s.position!!.lat, 1e-9)
        assertEquals(-92.997467, s.position!!.lon, 1e-9)

        assertNull(WatchFiles.parseStatus("NAVSTATUS 1 42 nofix 1 0 0")!!.position)
        assertNull(WatchFiles.parseStatus(null))
        assertNull(WatchFiles.parseStatus("NAVSTATUS 1 42 off"))          // cut short
        assertNull(WatchFiles.parseStatus("NAVSTATUS 2 42 on 1 0 0"))     // other version
        assertNull(WatchFiles.parseStatus("NAVSTATUS 1 42 lost 1 0 0"))
    }

    @Test
    fun parsesTheHeadingWhenThereIsOne() {
        assertNull(WatchFiles.parseStatus("NAVSTATUS 1 42 off 3 45004921 -92997467\n")!!.headingDeg)   // older watch app
        assertEquals(270, WatchFiles.parseStatus("NAVSTATUS 1 42 off 3 45004921 -92997467 270\n")!!.headingDeg)
        assertNull(WatchFiles.parseStatus("NAVSTATUS 1 42 off 3 45004921 -92997467 -1")!!.headingDeg)      // unknown
        assertNull(WatchFiles.parseStatus("NAVSTATUS 1 42 off 3 45004921 -92997467 400")!!.headingDeg)     // nonsense
        assertNull(WatchFiles.parseStatus("NAVSTATUS 1 42 off 3 45004921 -92997467 90 x"))                // too many fields
    }
}
