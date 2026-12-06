package com.relevantidea.watchnav

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * One styled thing to draw: a line, or an area made of one or more rings
 * (filled even-odd, so inner rings are holes). Points are in the route's
 * local frame (metres).
 */
class MapFeature(val line: MapStyle.LineStyle?, val area: MapStyle.AreaStyle?, val parts: List<List<Metres>>) {
    val order: Int = line?.order ?: area!!.order
    val maxMpp: Double = line?.maxMpp ?: area!!.maxMpp
    val minX = parts.minOf { p -> p.minOf { it.x } }
    val minY = parts.minOf { p -> p.minOf { it.y } }
    val maxX = parts.maxOf { p -> p.maxOf { it.x } }
    val maxY = parts.maxOf { p -> p.maxOf { it.y } }

    fun overlaps(min: Metres, max: Metres) = minX <= max.x && min.x <= maxX && minY <= max.y && min.y <= maxY
}

/** OpenStreetMap data for the route map, from the Overpass API: the queries and reading the answers. */
object MapData {
    private val KEYS = listOf("highway", "railway", "waterway", "building", "landuse", "natural", "leisure")
    private val AREA_KEYS = listOf("building", "landuse", "natural", "leisure", "waterway")
    /** Lines are drawn up to half their width past a tile's edge: fetch a little around each box. */
    const val BOX_MARGIN_M = 10.0

    /** Overpass bbox: south, west, north, east. */
    private fun bbox(south: LatLon, north: LatLon) =
        String.format(Locale.US, "%.6f,%.6f,%.6f,%.6f", south.lat, south.lon, north.lat, north.lon)

    /**
     * Everything the style draws inside each of [boxes] (south-west, north-east corners): the ways
     * and the multipolygon relations as two queries, so they can run at the same time.
     */
    fun corridorQueries(boxes: List<Pair<LatLon, LatLon>>): List<String> {
        val keyRegex = KEYS.joinToString("|", "^(", ")$")
        val areaRegex = AREA_KEYS.joinToString("|", "^(", ")$")
        val ways = StringBuilder("[out:json][timeout:90];\n(\n")
        val relations = StringBuilder("[out:json][timeout:90];\n(\n")
        for ((sw, ne) in boxes) {
            val b = bbox(sw, ne)
            ways.append("  way[~\"$keyRegex\"~\".\"]($b);\n")
            relations.append("  relation[\"type\"=\"multipolygon\"][~\"$areaRegex\"~\".\"]($b);\n")
        }
        return listOf(ways.append(");\nout geom;\n").toString(), relations.append(");\nout geom;\n").toString())
    }

    /** What the style still draws at [mpp] (larger features only), inside one box. */
    fun overviewQuery(sw: LatLon, ne: LatLon, mpp: Double): String {
        val b = bbox(sw, ne)
        val sb = StringBuilder("[out:json][timeout:90];\n(\n")
        for ((kv, style) in MapStyle.LINES) {
            if (MapStyle.visible(style.maxMpp, mpp)) sb.append("  way[\"${kv.first}\"=\"${kv.second}\"]($b);\n")
        }
        for ((kv, style) in MapStyle.AREAS) {
            if (!MapStyle.visible(style.maxMpp, mpp)) continue
            val filter = if (kv.second == "*") "[\"${kv.first}\"]" else "[\"${kv.first}\"=\"${kv.second}\"]"
            sb.append("  way$filter($b);\n")
            sb.append("  relation[\"type\"=\"multipolygon\"]$filter($b);\n")
        }
        return sb.append(");\nout geom;\n").toString()
    }

    /** The styled features in Overpass JSON answers ("out geom"), merged in drawing order. */
    fun parse(answers: List<String>, frame: LocalFrame): List<MapFeature> =
        answers.flatMap { parse(it, frame) }.sortedBy { it.order }

    /** The styled features in an Overpass JSON answer ("out geom"), in drawing order. */
    fun parse(json: String, frame: LocalFrame): List<MapFeature> {
        val elements = JSONObject(json).optJSONArray("elements") ?: return emptyList()
        val out = ArrayList<MapFeature>()
        for (i in 0 until elements.length()) {
            val e = elements.getJSONObject(i)
            val tags = tagsOf(e.optJSONObject("tags"))
            when (e.optString("type")) {
                "way" -> {
                    val pts = geometry(e.optJSONArray("geometry"), frame)
                    if (pts.size < 2) continue
                    MapStyle.lineStyle(tags)?.let { out += MapFeature(it, null, listOf(pts)) }
                    val area = MapStyle.areaStyle(tags)
                    if (area != null && pts.size >= 4 && pts.first() == pts.last()) out += MapFeature(null, area, listOf(pts))
                }
                "relation" -> {
                    if (tags["type"] != "multipolygon") continue
                    val area = MapStyle.areaStyle(tags) ?: continue
                    val members = e.optJSONArray("members") ?: continue
                    val lines = (0 until members.length()).map { members.getJSONObject(it) }
                        .filter { it.optString("type") == "way" }
                        .map { geometry(it.optJSONArray("geometry"), frame) }
                    val rings = assembleRings(lines)
                    if (rings.isNotEmpty()) out += MapFeature(null, area, rings)
                }
            }
        }
        out.sortBy { it.order }   // stable: equal orders keep the answer's order
        return out
    }

    /**
     * Join lines that share end points into closed rings (a multipolygon's
     * members are often pieces of its outline). A piece that cannot be closed
     * is closed straight.
     */
    fun assembleRings(lines: List<List<Metres>>): List<List<Metres>> {
        val open = lines.filter { it.size >= 2 }.map { it.toMutableList() }.toMutableList()
        val rings = ArrayList<List<Metres>>()
        while (open.isNotEmpty()) {
            val ring = open.removeAt(0)
            var joined = true
            while (ring.first() != ring.last() && joined) {
                joined = false
                val it = open.iterator()
                while (it.hasNext()) {
                    val piece = it.next()
                    when {
                        piece.first() == ring.last() -> ring.addAll(piece.drop(1))
                        piece.last() == ring.last() -> ring.addAll(piece.reversed().drop(1))
                        piece.last() == ring.first() -> ring.addAll(0, piece.dropLast(1))
                        piece.first() == ring.first() -> ring.addAll(0, piece.reversed().dropLast(1))
                        else -> continue
                    }
                    it.remove()
                    joined = true
                    break
                }
            }
            if (ring.first() != ring.last()) ring.add(ring.first())
            if (ring.size >= 4) rings += ring
        }
        return rings
    }

    private fun tagsOf(o: JSONObject?): Map<String, String> {
        if (o == null) return emptyMap()
        val m = HashMap<String, String>()
        for (k in o.keys()) m[k] = o.optString(k)
        return m
    }

    private fun geometry(a: JSONArray?, frame: LocalFrame): List<Metres> {
        if (a == null) return emptyList()
        val pts = ArrayList<Metres>(a.length())
        for (i in 0 until a.length()) {
            val p = a.optJSONObject(i) ?: continue   // null for members outside an "out geom(bbox)"
            pts += frame.toMetres(p.getDouble("lat"), p.getDouble("lon"))
        }
        return pts
    }
}
