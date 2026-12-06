package com.relevantidea.watchnav

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlin.math.ceil

/**
 * Builds routemap.bin for a route (docs/watch-files.md): fetches the map data
 * along the route and around the whole route from Overpass, draws the
 * close-up tiles and the overview, and encodes the file.
 */
class RouteMapBuilder(private val overpass: OverpassClient, private val log: (String) -> Unit) {

    class Result(val bytes: ByteArray, val tiles: Int, val millis: Long)

    class TooLongException(message: String) : Exception(message)

    private companion object {
        const val MM_PER_METRE = 1000.0
    }

    /** [points] as route.txt sends them: the first one is the map's origin. */
    suspend fun build(routeId: Long, points: List<LatLon>): Result {
        val start = System.currentTimeMillis()
        val frame = LocalFrame(LocalFrame.e6(points[0].lat), LocalFrame.e6(points[0].lon))
        val route = points.map { frame.toMetres(it.lat, it.lon) }
        val mpp = RouteMapGeometry.CLOSE_UP_MPP.toDouble()
        val size = RouteMapGeometry.TILE_SIZE
        val screen = RouteMapGeometry.SCREEN_SIZE
        val tiles = RouteMapGeometry.corridorTiles(route, mpp).sortedWith(compareBy({ it.second }, { it.first }))
        if (tiles.size > RouteMapGeometry.MAX_TILES) {
            throw TooLongException("route too long for a map (${tiles.size} tiles, at most ${RouteMapGeometry.MAX_TILES})")
        }

        // The overview's centre and scale, rounded to what the file stores and the watch reads back.
        val (centre0, overviewMpp0) = RouteMapGeometry.wholeRouteView(route)
        val (ovLat, ovLon) = frame.toE6(centre0)
        val ovMm = ceil(overviewMpp0 * MM_PER_METRE).toInt()
        val overviewMpp = ovMm / MM_PER_METRE
        val centre = frame.fromE6(ovLat, ovLon)
        val half = screen / 2 * overviewMpp

        // The corridor's ways, its multipolygons and the overview's data, all at once: the wait is
        // mostly the server's queue, so this costs the slowest query instead of the sum.
        val sw = frame.toLatLon(Metres(centre.x - half, centre.y - half))
        val ne = frame.toLatLon(Metres(centre.x + half, centre.y + half))
        val queries = MapData.corridorQueries(corridorBoxes(tiles, frame, mpp)) + MapData.overviewQuery(sw, ne, overviewMpp)
        val answers = coroutineScope { queries.map { async { overpass.query(it) } }.awaitAll() }
        val names = listOf("ways", "areas", "overview")
        log("map data: " + answers.mapIndexed { i, a -> "${names[i]} ${a.millis / 1000.0} s (${a.server})" }.joinToString(", "))
        val corridor = MapData.parse(answers.take(2).map { it.json }, frame)
        val wide = MapData.parse(answers[2].json, frame)
        log("map data: ${corridor.size} features along the route, ${wide.size} for the overview")

        return withContext(Dispatchers.Default) {
            val records = LinkedHashMap<Pair<Int, Int>, ByteArray>()
            for ((col, row) in tiles) {
                val pixels = MapRenderer.render(corridor, mpp, (col * size).toDouble(), (row * size).toDouble(), size, size)
                if (pixels.any { it.toInt() != 0 }) records[col to row] = RouteMapCodec.encodeTile(pixels, size, size)
            }
            val overviewPixels = MapRenderer.render(
                wide, overviewMpp, centre.x / overviewMpp - screen / 2, -centre.y / overviewMpp - screen / 2, screen, screen,
            )
            val overview = RouteMapCodec.Overview(ovLat, ovLon, ovMm, RouteMapCodec.encodeTile(overviewPixels, screen, screen))
            val pack = if (records.isEmpty()) null else RouteMapCodec.encodePack(records, size)
            val bytes = RouteMapCodec.encodeRouteMap(
                routeId, frame.originLatE6, frame.originLonE6, RouteMapGeometry.CLOSE_UP_MPP, overview, pack,
            )
            Result(bytes, records.size, System.currentTimeMillis() - start)
        }
    }

    /** The corridor's tiles as few boxes: each row's runs of neighbouring tiles. */
    private fun corridorBoxes(tiles: List<Pair<Int, Int>>, frame: LocalFrame, mpp: Double): List<Pair<LatLon, LatLon>> {
        val boxes = ArrayList<Pair<LatLon, LatLon>>()
        for ((row, inRow) in tiles.groupBy { it.second }.toSortedMap()) {
            val cols = inRow.map { it.first }.sorted()
            var first = cols[0]
            for (i in cols.indices) {
                val last = cols[i]
                if (i + 1 < cols.size && cols[i + 1] == last + 1) continue
                val (minA, _) = RouteMapGeometry.tileBox(first, row, mpp, margin = MapData.BOX_MARGIN_M)
                val (_, maxB) = RouteMapGeometry.tileBox(last, row, mpp, margin = MapData.BOX_MARGIN_M)
                boxes += frame.toLatLon(minA) to frame.toLatLon(maxB)
                if (i + 1 < cols.size) first = cols[i + 1]
            }
        }
        return boxes
    }
}
