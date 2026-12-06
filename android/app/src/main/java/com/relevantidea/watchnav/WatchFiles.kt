package com.relevantidea.watchnav

import java.text.Normalizer
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * The files shared with the watch app, as described in docs/watch-files.md:
 * route.txt (phone -> watch) and status.txt (watch -> phone).
 */

data class LatLon(val lat: Double, val lon: Double)

enum class Profile(val wire: String, val orsName: String, val label: String) {
    WALK("walk", "foot-walking", "Walk"),
    CYCLE("cycle", "cycling-regular", "Cycle"),
    DRIVE("drive", "driving-car", "Drive"),
}

enum class Units(val wire: String, val label: String) {
    IMPERIAL("imperial", "Miles / feet"),
    METRIC("metric", "Kilometres / metres"),
}

/** One maneuver. [type] uses OpenRouteService numbering; [pointIndex] indexes [Route.points]. */
data class Step(val type: Int, val pointIndex: Int, val text: String)

data class Route(val points: List<LatLon>, val steps: List<Step>, val distanceM: Double)

enum class WatchState { IDLE, NOFIX, ON, OFF, ARRIVED }

/** [headingDeg]: the watch's direction of travel, degrees from north, or null when unknown. */
data class WatchStatus(val routeId: Long, val state: WatchState, val step: Int, val position: LatLon?, val headingDeg: Int? = null)

object WatchFiles {
    const val FOLDER = "/Apps/Navigate"
    const val ROUTE = "$FOLDER/route.txt"
    const val STATUS = "$FOLDER/status.txt"
    const val ROUTE_MAP = "$FOLDER/routemap.bin"

    const val FORMAT_VERSION = 1
    const val MAX_POINTS = 1000
    const val MAX_STEPS = 200
    const val MAX_TEXT = 80

    private const val INITIAL_TOLERANCE_M = 3.0

    /** route.txt for [route]. The route is simplified to fit the watch's limits. */
    fun encodeRoute(id: Long, route: Route, profile: Profile, units: Units): String {
        val fitted = fitToWatch(route)
        val sb = StringBuilder()
        sb.append("NAVROUTE $FORMAT_VERSION $id ${profile.wire} ${units.wire} ")
            .append(fitted.distanceM.roundToLong()).append(' ')
            .append(fitted.points.size).append(' ').append(fitted.steps.size).append('\n')
        for (p in fitted.points) {
            sb.append("P ").append(e6(p.lat)).append(' ').append(e6(p.lon)).append('\n')
        }
        for (s in fitted.steps) {
            sb.append("S ").append(s.type).append(' ').append(s.pointIndex).append(' ')
                .append(asciiText(s.text)).append('\n')
        }
        sb.append("END ").append(id).append('\n')
        return sb.toString()
    }

    /** route.txt meaning "no route": the watch stops navigating. */
    fun encodeNoRoute(id: Long, units: Units): String =
        "NAVROUTE $FORMAT_VERSION $id none ${units.wire} 0 0 0\nEND $id\n"

    /** Parse status.txt, or null if it is missing, cut short or malformed. */
    fun parseStatus(text: String?): WatchStatus? {
        val line = text?.lineSequence()?.firstOrNull()?.trim() ?: return null
        val f = line.split(' ')
        // 7 fields, or 8 with the heading (watch apps that know it).
        if (f.size !in 7..8 || f[0] != "NAVSTATUS" || f[1] != FORMAT_VERSION.toString()) return null
        val state = when (f[3]) {
            "idle" -> WatchState.IDLE
            "nofix" -> WatchState.NOFIX
            "on" -> WatchState.ON
            "off" -> WatchState.OFF
            "arrived" -> WatchState.ARRIVED
            else -> return null
        }
        val id = f[2].toLongOrNull() ?: return null
        val step = f[4].toIntOrNull() ?: return null
        val lat = f[5].toLongOrNull() ?: return null
        val lon = f[6].toLongOrNull() ?: return null
        val pos = if (lat == 0L && lon == 0L) null else LatLon(lat / 1e6, lon / 1e6)
        val heading = f.getOrNull(7)?.toIntOrNull()?.takeIf { it in 0..359 }
        return WatchStatus(id, state, step, pos, heading)
    }

    /** Printable ASCII only (the watch's fonts), accents dropped, at most [MAX_TEXT] bytes. */
    fun asciiText(text: String): String {
        val folded = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .map { c -> if (c in ' '..'~') c else if (c.isWhitespace()) ' ' else '?' }
            .joinToString("")
            .trim()
        return folded.take(MAX_TEXT).trimEnd()
    }

    /**
     * Simplify the line until it has at most [MAX_POINTS] points, always keeping
     * every maneuver point, and remap the steps onto the kept points. Steps past
     * [MAX_STEPS] are dropped, keeping the arrival.
     */
    fun fitToWatch(route: Route): Route {
        val steps = if (route.steps.size <= MAX_STEPS) route.steps
        else route.steps.take(MAX_STEPS - 1) + route.steps.last()

        val forced = BooleanArray(route.points.size)
        forced[0] = true
        forced[route.points.size - 1] = true
        steps.forEach { forced[it.pointIndex.coerceIn(0, route.points.size - 1)] = true }

        var tolerance = INITIAL_TOLERANCE_M
        var kept: List<Int>
        while (true) {
            kept = simplify(route.points, forced, tolerance)
            if (kept.size <= MAX_POINTS) break
            tolerance *= 1.5
        }
        val newIndex = IntArray(route.points.size)
        kept.forEachIndexed { i, original -> newIndex[original] = i }
        val remapped = steps.map { it.copy(pointIndex = newIndex[it.pointIndex.coerceIn(0, route.points.size - 1)]) }
        return Route(kept.map { route.points[it] }, remapped, route.distanceM)
    }

    /** Douglas-Peucker on a local flat projection; returns kept indices in order. */
    private fun simplify(points: List<LatLon>, forced: BooleanArray, toleranceM: Double): List<Int> {
        if (points.size <= 2) return points.indices.toList()
        val lat0 = points[0].lat
        val mLat = 111_195.0
        val mLon = mLat * cos(Math.toRadians(lat0))
        val xs = DoubleArray(points.size) { (points[it].lon - points[0].lon) * mLon }
        val ys = DoubleArray(points.size) { (points[it].lat - lat0) * mLat }
        val keep = forced.copyOf()

        // Split at every forced point first, then simplify each stretch.
        val anchors = keep.indices.filter { keep[it] }
        val stack = ArrayDeque<Pair<Int, Int>>()
        for (k in 0 until anchors.size - 1) stack.addLast(anchors[k] to anchors[k + 1])
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            if (b - a < 2) continue
            var worst = -1.0
            var worstAt = -1
            for (i in a + 1 until b) {
                val d = distanceToSegment(xs[i], ys[i], xs[a], ys[a], xs[b], ys[b])
                if (d > worst) { worst = d; worstAt = i }
            }
            if (worst > toleranceM) {
                keep[worstAt] = true
                stack.addLast(a to worstAt)
                stack.addLast(worstAt to b)
            }
        }
        return keep.indices.filter { keep[it] }
    }

    private fun distanceToSegment(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0.0) 0.0 else (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0.0, 1.0)
        val qx = ax + t * dx - px
        val qy = ay + t * dy - py
        return sqrt(qx * qx + qy * qy)
    }

    private fun e6(deg: Double): Long = (deg * 1e6).roundToLong()
}
