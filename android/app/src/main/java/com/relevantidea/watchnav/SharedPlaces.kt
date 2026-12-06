package com.relevantidea.watchnav

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder

/**
 * A place handed to Watch Nav by another app: shared from Google Maps (its
 * name, address and a link), or opened as a geo: or Google Maps link. It has
 * coordinates when the link carries them; otherwise [searchText] is looked up.
 */
data class SharedPlace(val label: String, val position: LatLon?, val searchText: String, val link: String?)

object SharedPlaces {
    private val URL_IN_TEXT = Regex("""https?://\S+""")
    private val PLACE_COORDS = Regex("""!3d(-?\d+(?:\.\d+)?)!4d(-?\d+(?:\.\d+)?)""")
    private val VIEWPORT_COORDS = Regex("""@(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)""")
    private val LAT_LON = Regex("""^\s*(-?\d+(?:\.\d+)?)\s*,\s*(-?\d+(?:\.\d+)?)\s*(?:\((.*)\))?\s*$""")
    private val PLACE_NAME = Regex("""/maps/place/([^/@?]+)""")
    /** Query parameters that hold a destination, best first. */
    private val PLACE_PARAMS = listOf("destination", "daddr", "query", "q", "ll", "center")
    private val MAPS_HOSTS = Regex("""^(www\.|maps\.)?google\.[a-z.]+$|^maps\.app\.goo\.gl$|^goo\.gl$""")

    /** What an incoming intent carries, or null if it is not a place. */
    fun fromIntent(action: String?, data: String?, text: String?, subject: String?): SharedPlace? = when (action) {
        "android.intent.action.VIEW" -> data?.let { if (it.startsWith("geo:")) fromGeoUri(it) else fromLink(it, null) }
        "android.intent.action.SEND" -> text?.let { fromSharedText(it, subject) }
        else -> null
    }

    /** "Name\nAddress\nhttps://maps.app.goo.gl/..." as Google Maps shares it (any part may be missing). */
    fun fromSharedText(text: String, subject: String?): SharedPlace? {
        val link = URL_IN_TEXT.find(text)?.value?.trimEnd('.', ',', ')')
        val lines = text.replace(link ?: "\u0000", "").lines().map { it.trim() }.filter { it.isNotEmpty() }
        val name = lines.firstOrNull() ?: subject?.trim().orEmpty()
        val search = lines.joinToString(", ").ifEmpty { subject?.trim().orEmpty() }
        if (link == null) {
            LAT_LON.matchEntire(search)?.let { return coordsPlace(it, name) }
            return if (search.isEmpty()) null else SharedPlace(name, null, search, null)
        }
        return fromLink(link, name.ifEmpty { null })?.copy(searchText = search)
            ?: if (search.isEmpty()) null else SharedPlace(name, null, search, null)   // not a Maps link: look up the text
    }

    /** A Google Maps link: its coordinates and place name, when the link has them. */
    fun fromLink(link: String, name: String?): SharedPlace? {
        val uri = try { URI(link) } catch (e: Exception) { return null }
        if (uri.host == null || !MAPS_HOSTS.matches(uri.host)) return null
        val label = name ?: PLACE_NAME.find(link)?.groupValues?.get(1)?.let(::decode).orEmpty()
        return SharedPlace(label, coordinatesFromUrl(link), label, link)
    }

    /** geo:lat,lon, geo:lat,lon?q=lat,lon(Label) or geo:0,0?q=some address. */
    fun fromGeoUri(uri: String): SharedPlace? {
        val body = uri.removePrefix("geo:")
        val (coords, query) = body.split('?', limit = 2).let { it[0] to it.getOrNull(1) }
        val q = query?.split('&')?.firstOrNull { it.startsWith("q=") }?.removePrefix("q=")?.let(::decode)
        if (q != null) {
            LAT_LON.matchEntire(q)?.let { return coordsPlace(it, it.groupValues[3]) }
            if (q.isNotBlank()) return SharedPlace(q, null, q, null)
        }
        val m = LAT_LON.matchEntire(coords.substringBefore(';')) ?: return null
        val pos = LatLon(m.groupValues[1].toDouble(), m.groupValues[2].toDouble())
        return if (pos.lat == 0.0 && pos.lon == 0.0) null else SharedPlace("", pos, "", null)
    }

    /** The destination's coordinates in a Google Maps URL: the place pin first, then parameters, then the view. */
    fun coordinatesFromUrl(url: String): LatLon? {
        PLACE_COORDS.findAll(url).lastOrNull()?.let { return LatLon(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }
        val params = query(url)
        for (name in PLACE_PARAMS) {
            val m = params[name]?.let { LAT_LON.matchEntire(it) } ?: continue
            return LatLon(m.groupValues[1].toDouble(), m.groupValues[2].toDouble())
        }
        return VIEWPORT_COORDS.find(url)?.let { LatLon(it.groupValues[1].toDouble(), it.groupValues[2].toDouble()) }
    }

    /** Text to look up in a link without coordinates (?q=an address). */
    fun searchTextFromUrl(url: String): String? {
        val params = query(url)
        return PLACE_PARAMS.firstNotNullOfOrNull { params[it]?.takeIf { v -> v.isNotBlank() && LAT_LON.matchEntire(v) == null } }
            ?: PLACE_NAME.find(url)?.groupValues?.get(1)?.let(::decode)
    }

    private fun coordsPlace(m: MatchResult, label: String) =
        SharedPlace(label, LatLon(m.groupValues[1].toDouble(), m.groupValues[2].toDouble()), label, null)

    private fun query(url: String): Map<String, String> {
        val q = url.substringAfter('?', "").substringBefore('#')
        if (q.isEmpty()) return emptyMap()
        return q.split('&').mapNotNull { p ->
            val k = p.substringBefore('=')
            if (k.isEmpty()) null else k to decode(p.substringAfter('=', ""))
        }.toMap()
    }

    private fun decode(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (e: Exception) { s }

    /**
     * Follow a short link (maps.app.goo.gl) to the full Google Maps URL, which
     * carries the coordinates. Returns the last URL reached.
     */
    suspend fun expandLink(link: String, maxHops: Int = 6): String = withContext(Dispatchers.IO) {
        var current = link
        repeat(maxHops) {
            val conn = URL(current).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 10_000
                conn.readTimeout = 10_000
                conn.setRequestProperty("User-Agent", "WatchNav/0.1")
                val code = conn.responseCode
                val next = conn.getHeaderField("Location")
                if (code !in 300..399 || next == null) return@withContext current
                current = URL(URL(current), next).toString()
                // A consent page keeps the real link in its "continue" parameter.
                query(current)["continue"]?.takeIf { URI(current).host?.startsWith("consent.") == true }?.let { current = it }
            } finally {
                conn.disconnect()
            }
        }
        current
    }
}
