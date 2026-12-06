package com.relevantidea.watchnav

import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/** A point in metres east (x) and north (y) of a frame's origin. */
data class Metres(val x: Double, val y: Double)

/**
 * The route's flat local frame, as the watch's Route::toLocal: metres east and
 * north of its first point (in microdegrees, as route.txt sends it).
 */
class LocalFrame(val originLatE6: Int, val originLonE6: Int) {
    private val metresPerE6Lon = METRES_PER_E6_LAT * cos(Math.toRadians(originLatE6 * 1e-6))

    fun toMetres(lat: Double, lon: Double): Metres = fromE6(e6(lat), e6(lon))

    fun fromE6(latE6: Int, lonE6: Int) =
        Metres((lonE6 - originLonE6) * metresPerE6Lon, (latE6 - originLatE6) * METRES_PER_E6_LAT)

    fun toE6(m: Metres): Pair<Int, Int> =
        (originLatE6 + (m.y / METRES_PER_E6_LAT).roundToInt()) to (originLonE6 + (m.x / metresPerE6Lon).roundToInt())

    fun toLatLon(m: Metres): LatLon {
        val (lat, lon) = toE6(m)
        return LatLon(lat / 1e6, lon / 1e6)
    }

    companion object {
        const val METRES_PER_E6_LAT = 0.111195
        fun e6(degrees: Double): Int = Math.round(degrees * 1e6).toInt()
    }
}

/** Which part of the map goes into routemap.bin. Kept identical to tools/maptiles/maptiles.py. */
object RouteMapGeometry {
    const val CLOSE_UP_MPP = 2                 // the watch's kZoomMetresPerPixel[0]
    const val TILE_SIZE = 128
    const val SCREEN_SIZE = 240                // the watch's screen, and the overview's size
    const val CORRIDOR_REACH_PX = 180.0        // tiles within this of the route: half the screen plus a margin
    /** No map for a longer route (about 20 km): the file and the map servers' load grow with it. */
    const val MAX_TILES = 300
    private const val CORRIDOR_STEP_PX = 16.0  // the route is sampled this often
    private const val WHOLE_ROUTE_RADIUS_PX = 96.0
    private const val MIN_METRES_PER_PIXEL = 0.5

    /** Tiles (col, row) with any part within [reachPx] of the route line, at [mpp]. */
    fun corridorTiles(points: List<Metres>, mpp: Double, size: Int = TILE_SIZE,
                      reachPx: Double = CORRIDOR_REACH_PX, stepPx: Double = CORRIDOR_STEP_PX): Set<Pair<Int, Int>> {
        val samples = ArrayList<Pair<Double, Double>>()
        for (k in 0 until points.size - 1) {
            val px0 = points[k].x / mpp; val py0 = -points[k].y / mpp
            val px1 = points[k + 1].x / mpp; val py1 = -points[k + 1].y / mpp
            val n = max(1, ceil(hypot(px1 - px0, py1 - py0) / stepPx).toInt())
            for (i in 0 until n) samples += (px0 + (px1 - px0) * i / n) to (py0 + (py1 - py0) * i / n)
        }
        samples += (points.last().x / mpp) to (-points.last().y / mpp)
        val tiles = HashSet<Pair<Int, Int>>()
        for ((px, py) in samples) {
            for (col in floor((px - reachPx) / size).toInt()..floor((px + reachPx) / size).toInt()) {
                for (row in floor((py - reachPx) / size).toInt()..floor((py + reachPx) / size).toInt()) {
                    val dx = maxOf(col * size - px, 0.0, px - (col + 1) * size)
                    val dy = maxOf(row * size - py, 0.0, py - (row + 1) * size)
                    if (dx * dx + dy * dy <= reachPx * reachPx) tiles += col to row
                }
            }
        }
        return tiles
    }

    /** Centre and metres per pixel framing the whole route, as the watch's makeView. */
    fun wholeRouteView(points: List<Metres>): Pair<Metres, Double> {
        val minX = points.minOf { it.x }; val maxX = points.maxOf { it.x }
        val minY = points.minOf { it.y }; val maxY = points.maxOf { it.y }
        val diagonal = hypot(maxX - minX, maxY - minY)
        return Metres((minX + maxX) / 2, (minY + maxY) / 2) to max(diagonal / (2 * WHOLE_ROUTE_RADIUS_PX), MIN_METRES_PER_PIXEL)
    }

    /** The box (min, max) a tile covers, in metres, grown by [margin]. */
    fun tileBox(col: Int, row: Int, mpp: Double, size: Int = TILE_SIZE, margin: Double = 0.0): Pair<Metres, Metres> =
        Metres(col * size * mpp - margin, -(row + 1) * size * mpp - margin) to
            Metres((col + 1) * size * mpp + margin, -row * size * mpp + margin)
}
