package com.relevantidea.watchnav

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Place(val label: String, val position: LatLon)

/**
 * OpenRouteService, hosted by HeiGIT: address search (Pelias) and directions.
 * The API key is the user's own, from their OpenRouteService account. The
 * old api.openrouteservice.org host was retired on 2026-11-24.
 */
class OrsClient(private val apiKey: String) {

    class OrsException(message: String) : IOException(message)

    private companion object {
        const val GEOCODE_URL = "https://api.heigit.org/pelias/v1/search"
        const val DIRECTIONS_URL = "https://api.heigit.org/openrouteservice/v2/directions"
        const val TIMEOUT_MS = 15_000
        const val SEARCH_RESULTS = 6
    }

    /**
     * Places matching [text], nearest to [near] first when given. With [withinKm] (and [near]) only
     * places within that distance of [near]: "focus" alone is a soft preference.
     */
    suspend fun search(text: String, near: LatLon?, withinKm: Double? = null): List<Place> = withContext(Dispatchers.IO) {
        val q = StringBuilder("$GEOCODE_URL?size=$SEARCH_RESULTS")
            .append("&text=").append(URLEncoder.encode(text, "UTF-8"))
        if (near != null) q.append("&focus.point.lat=${near.lat}&focus.point.lon=${near.lon}")
        if (near != null && withinKm != null) {
            q.append("&boundary.circle.lat=${near.lat}&boundary.circle.lon=${near.lon}&boundary.circle.radius=$withinKm")
        }
        parsePlaces(request(q.toString(), body = null))
    }

    /**
     * A route from [from] to [to]. With [headingDeg] (the direction of travel, when driving or
     * cycling) the route starts the way the user is going: without it the planner may assume the
     * opposite direction, and its first turn is then the wrong way. If ORS can't route with the
     * heading, the route is planned without it and [onHeadingRefused] says why.
     */
    suspend fun route(
        profile: Profile, from: LatLon, to: LatLon, headingDeg: Int? = null,
        onHeadingRefused: (String) -> Unit = {},
    ): Route =
        withContext(Dispatchers.IO) {
            val url = "$DIRECTIONS_URL/${profile.orsName}/geojson"
            val heading = headingDeg.takeIf { profile != Profile.WALK }   // on foot you just turn round
            if (heading != null) {
                try {
                    return@withContext parseRoute(request(url, routeRequest(from, to, heading).toString()))
                } catch (e: OrsException) {
                    // e.g. no road within reach that runs this way: plan without the heading
                    onHeadingRefused(e.message.orEmpty())
                }
            }
            parseRoute(request(url, routeRequest(from, to, null).toString()))
    }

    private fun request(url: String, body: String?): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = TIMEOUT_MS
            conn.readTimeout = TIMEOUT_MS
            conn.setRequestProperty("Authorization", apiKey)
            conn.setRequestProperty("Accept", "application/json, application/geo+json")
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw OrsException("OpenRouteService HTTP $code: ${errorMessage(text)}")
            return text
        } finally {
            conn.disconnect()
        }
    }
}

/** Parsing of OpenRouteService responses, separate so it can be unit-tested. */
/** The directions request: start and end, and the start's bearing filter when [headingDeg] is given. */
fun routeRequest(from: LatLon, to: LatLon, headingDeg: Int?): JSONObject {
    val body = JSONObject()
        .put("coordinates", JSONArray().put(JSONArray().put(from.lon).put(from.lat))
            .put(JSONArray().put(to.lon).put(to.lat)))
        .put("instructions", true)
        .put("units", "m")
        .put("language", "en")
    if (headingDeg != null) {
        // [bearing, allowed deviation] per waypoint; an empty pair leaves the destination free.
        // The server passes the bearing to GraphHopper as the start heading for every profile
        // (the API schema calls it cycling-only, the code does not), and ignores the deviation.
        body.put("bearings", JSONArray().put(JSONArray().put(headingDeg).put(HEADING_DEVIATION_DEG)).put(JSONArray()))
    }
    return body
}

/** How far the road at the start may differ from the direction of travel. */
const val HEADING_DEVIATION_DEG = 45

fun parsePlaces(json: String): List<Place> {
    val features = JSONObject(json).optJSONArray("features") ?: return emptyList()
    return (0 until features.length()).mapNotNull { i ->
        val f = features.getJSONObject(i)
        val c = f.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@mapNotNull null
        val label = f.optJSONObject("properties")?.optString("label").orEmpty()
        Place(label.ifEmpty { "${c.getDouble(1)}, ${c.getDouble(0)}" }, LatLon(c.getDouble(1), c.getDouble(0)))
    }
}

fun parseRoute(json: String): Route {
    val feature = JSONObject(json).optJSONArray("features")?.optJSONObject(0)
        ?: throw OrsClient.OrsException("no route in the response")
    val coords = feature.getJSONObject("geometry").getJSONArray("coordinates")
    val points = (0 until coords.length()).map { i ->
        val c = coords.getJSONArray(i)
        LatLon(c.getDouble(1), c.getDouble(0))
    }
    val props = feature.getJSONObject("properties")
    val segments = props.getJSONArray("segments")
    val steps = mutableListOf<Step>()
    for (s in 0 until segments.length()) {
        val jsSteps = segments.getJSONObject(s).optJSONArray("steps") ?: continue
        for (i in 0 until jsSteps.length()) {
            val st = jsSteps.getJSONObject(i)
            steps += Step(
                type = st.getInt("type"),
                pointIndex = st.getJSONArray("way_points").getInt(0),
                text = st.optString("instruction"),
            )
        }
    }
    if (points.size < 2 || steps.isEmpty()) throw OrsClient.OrsException("route has no steps")
    val distance = props.optJSONObject("summary")?.optDouble("distance", 0.0) ?: 0.0
    return Route(points, steps, distance)
}

private fun errorMessage(body: String): String = try {
    val err = JSONObject(body).opt("error")
    when (err) {
        is JSONObject -> err.optString("message", body)
        is String -> err
        else -> body.take(200)
    }
} catch (e: Exception) {
    body.take(200)
}
