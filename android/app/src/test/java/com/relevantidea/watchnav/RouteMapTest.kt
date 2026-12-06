package com.relevantidea.watchnav

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot

class RouteMapTest {

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    // --- codec: same bytes as the watch's MapTiles tests and test_maptiles.py ---

    @Test
    fun tileMatchesTheWatchDecoderTest() {
        val t = RouteMapCodec.encodeTile(bytes(3, 3, 3, 12, 12, 12, 12, 12), 4, 2)
        assertArrayEquals(bytes('N'.code, 'V'.code, 'T'.code, '1'.code, 4, 0, 2, 0, 0x03, 0x41, 0x0C, 0x43), t)
    }

    @Test
    fun longRuns() {
        val t = RouteMapCodec.encodeTile(ByteArray(128 * 128) { 0x15 }, 128, 128)
        assertArrayEquals(bytes(0x15, 0xBF, 0xBF, 0xBF, 0xBE, 0x7E), t.copyOfRange(8, t.size))
    }

    @Test
    fun packHeaderAndIndex() {
        val a = RouteMapCodec.encodeTile(ByteArray(128 * 128) { 1 }, 128, 128)
        val b = RouteMapCodec.encodeTile(ByteArray(128 * 128) { 2 }, 128, 128)
        val pack = RouteMapCodec.encodePack(mapOf((-2 to -1) to a, (1 to 1) to b), 128)
        val bb = ByteBuffer.wrap(pack).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("NVP1", String(pack, 0, 4))
        assertEquals(128, bb.getShort(4).toInt())
        assertEquals(-2, bb.getInt(8))
        assertEquals(-1, bb.getInt(12))
        assertEquals(4, bb.getShort(16).toInt())
        assertEquals(3, bb.getShort(18).toInt())
        val indexEnd = 20 + 4 * 12
        assertEquals(indexEnd, bb.getInt(20))                         // first cell
        assertEquals(0, bb.getInt(24))                                // no tile
        assertEquals(indexEnd + a.size, bb.getInt(20 + 4 * (2 * 4 + 3)))   // last cell
    }

    @Test
    fun routeMapHeader() {
        val overview = RouteMapCodec.Overview(45002000, -92998000, 12345, ByteArray(100))
        val pack = ByteArray(50)
        val file = RouteMapCodec.encodeRouteMap(7, 45000000, -93000000, 2, overview, pack)
        val bb = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("NVR1", String(file, 0, 4))
        assertEquals(7, bb.getInt(4))
        assertEquals(45000000, bb.getInt(8))
        assertEquals(-93000000, bb.getInt(12))
        assertEquals(2, bb.getShort(16).toInt())
        assertEquals(45002000, bb.getInt(20))
        assertEquals(-92998000, bb.getInt(24))
        assertEquals(12345, bb.getInt(28))
        assertEquals(44, bb.getInt(32))         // overview right after the header
        assertEquals(144, bb.getInt(36))        // then the pack
        assertEquals(194, bb.getInt(40))
        assertEquals(194, file.size)
        // A route id past 2^31 still goes out as its low 32 bits, as the watch reads it.
        val big = RouteMapCodec.encodeRouteMap(3_000_000_000L, 0, 0, 2, null, null)
        assertEquals(3_000_000_000L, ByteBuffer.wrap(big).order(ByteOrder.LITTLE_ENDIAN).getInt(4).toLong() and 0xFFFFFFFFL)
        assertEquals(0, ByteBuffer.wrap(big).order(ByteOrder.LITTLE_ENDIAN).getInt(32))
    }

    // --- geometry: same cases as test_maptiles.py ---

    @Test
    fun frameRoundTrip() {
        val f = LocalFrame(45000000, -93000000)
        val m = f.fromE6(45004497, -92993640)
        assertEquals(45004497 to -92993640, f.toE6(m))
        assertEquals(1000 * LocalFrame.METRES_PER_E6_LAT, f.fromE6(45001000, -93000000).y, 1e-9)
    }

    @Test
    fun wholeRouteViewMatchesTheWatch() {
        val (c, mpp) = RouteMapGeometry.wholeRouteView(listOf(Metres(0.0, 0.0), Metres(0.0, 500.0), Metres(500.0, 500.0)))
        assertEquals(Metres(250.0, 250.0), c)
        assertEquals(hypot(500.0, 500.0) / 192, mpp, 1e-12)
        assertEquals(0.5, RouteMapGeometry.wholeRouteView(listOf(Metres(0.0, 0.0), Metres(10.0, 0.0))).second, 0.0)
    }

    @Test
    fun corridorFollowsTheRoute() {
        val tiles = RouteMapGeometry.corridorTiles(listOf(Metres(0.0, 0.0), Metres(1000.0, 0.0)), 2.0)
        assertEquals((-2..5).toList(), tiles.map { it.first }.distinct().sorted())
        assertEquals(listOf(-2, -1, 0, 1), tiles.map { it.second }.distinct().sorted())
        assertFalse((-2 to -2) in tiles)
        assertTrue((0 to -2) in tiles)
    }

    // --- Overpass data ---

    private val frame = LocalFrame(46870000, -98500000)

    private fun geom(vararg latLon: Pair<Double, Double>) =
        latLon.joinToString(",", "[", "]") { "{\"lat\":${it.first},\"lon\":${it.second}}" }

    @Test
    fun parsesLinesAreasAndMultipolygons() {
        val json = """
        {"elements":[
          {"type":"way","id":1,"tags":{"highway":"residential","name":"A"},"geometry":${geom(46.87 to -98.5, 46.871 to -98.5)}},
          {"type":"way","id":2,"tags":{"building":"yes"},"geometry":${geom(46.87 to -98.5, 46.87 to -98.499, 46.8705 to -98.499, 46.87 to -98.5)}},
          {"type":"way","id":3,"tags":{"building":"no","amenity":"x"},"geometry":${geom(46.87 to -98.5, 46.871 to -98.5, 46.87 to -98.5)}},
          {"type":"relation","id":4,"tags":{"type":"multipolygon","natural":"water"},"members":[
            {"type":"way","role":"outer","geometry":${geom(46.86 to -98.5, 46.86 to -98.49)}},
            {"type":"way","role":"outer","geometry":${geom(46.85 to -98.5, 46.85 to -98.49, 46.86 to -98.49)}},
            {"type":"way","role":"outer","geometry":${geom(46.86 to -98.5, 46.85 to -98.5)}},
            {"type":"node","role":"label","lat":46.855,"lon":-98.495}
          ]},
          {"type":"way","id":5,"tags":{"shop":"bakery"},"geometry":${geom(46.87 to -98.5, 46.871 to -98.5)}}
        ]}
        """
        val f = MapData.parse(json, frame)
        assertEquals(3, f.size)
        // Drawing order: water (10), building (30), road (50).
        assertEquals(MapStyle.WATER, f[0].area!!.colour)
        assertEquals(MapStyle.BUILDING, f[1].area!!.colour)
        assertEquals(MapStyle.MINOR, f[2].line!!.colour)
        // The three outline pieces form one closed ring of 4 corners.
        assertEquals(1, f[0].parts.size)
        val ring = f[0].parts[0]
        assertEquals(ring.first(), ring.last())
        assertEquals(5, ring.size)
    }

    @Test
    fun assemblesSeveralRingsAndClosesLeftovers() {
        val a = Metres(0.0, 0.0); val b = Metres(10.0, 0.0); val c = Metres(10.0, 10.0); val d = Metres(0.0, 10.0)
        val e = Metres(2.0, 2.0); val g = Metres(4.0, 2.0); val h = Metres(4.0, 4.0)
        val rings = MapData.assembleRings(listOf(listOf(a, b), listOf(c, b), listOf(c, d, a), listOf(e, g, h)))
        assertEquals(2, rings.size)
        assertEquals(listOf(a, b, c, d, a), rings[0])
        assertEquals(listOf(e, g, h, e), rings[1])   // an open piece is closed straight
    }

    @Test
    fun queriesNameTheBoxesAndOnlyVisibleClasses() {
        val (ways, areas) = MapData.corridorQueries(listOf(LatLon(46.8, -98.6) to LatLon(46.9, -98.5)))
        for (q in listOf(ways, areas)) {
            assertTrue(q.contains("(46.800000,-98.600000,46.900000,-98.500000)"))
            assertTrue(q.endsWith("out geom;\n"))
        }
        assertTrue(ways.contains("way[") && !ways.contains("relation["))
        assertTrue(areas.contains("relation[\"type\"=\"multipolygon\"]") && !areas.contains("way["))
        val o = MapData.overviewQuery(LatLon(46.8, -98.6), LatLon(46.9, -98.5), 20.0)
        assertTrue(o.contains("way[\"highway\"=\"primary\"]"))
        assertFalse(o.contains("residential"))   // hidden past 16 m/px
        assertFalse(o.contains("building"))
        assertTrue(o.contains("relation[\"type\"=\"multipolygon\"][\"natural\"=\"water\"]"))
    }

    @Test
    fun mergesAnswersInDrawingOrder() {
        val road = """{"elements":[{"type":"way","tags":{"highway":"primary"},"geometry":${geom(46.87 to -98.5, 46.871 to -98.5)}}]}"""
        val park = """{"elements":[{"type":"way","tags":{"leisure":"park"},"geometry":${geom(46.87 to -98.5, 46.87 to -98.499, 46.8705 to -98.499, 46.87 to -98.5)}}]}"""
        val f = MapData.parse(listOf(road, park), frame)
        assertEquals(listOf(MapStyle.GREEN, MapStyle.MAJOR), f.map { it.area?.colour ?: it.line!!.colour })
    }

    @Test
    fun recognisesErrorPagesAsNotJson() {
        assertTrue(OverpassClient.isJson("  {\"version\":0.6}"))
        assertFalse(OverpassClient.isJson("<?xml version=\"1.0\"?><html>runtime error</html>"))
    }

    @Test
    fun longRoutesKeepTheCoarsestClassesInTheOverview() {
        assertTrue(MapStyle.visible(32.0, 32.0))
        assertTrue(MapStyle.visible(32.0, 80.0))     // past the style's coarsest scale: still drawn
        assertFalse(MapStyle.visible(16.0, 80.0))    // residential streets stay hidden
        assertFalse(MapStyle.visible(2.0, 4.0))
        val o = MapData.overviewQuery(LatLon(46.8, -98.6), LatLon(46.9, -98.5), 80.0)
        assertTrue(o.contains("way[\"highway\"=\"motorway\"]"))
        assertTrue(o.contains("relation[\"type\"=\"multipolygon\"][\"natural\"=\"water\"]"))
        assertFalse(o.contains("residential"))
    }

    @Test
    fun coloursSnapToTheNearestLevel() {
        assertEquals(MapStyle.MAJOR, MapRenderer.toColour(0xFFFFAA00.toInt()))
        assertEquals(MapStyle.colour(1, 2, 3), MapRenderer.toColour(0xFF57A8FC.toInt()))
        assertEquals(0, MapRenderer.toColour(0xFF000000.toInt()))
    }
}
