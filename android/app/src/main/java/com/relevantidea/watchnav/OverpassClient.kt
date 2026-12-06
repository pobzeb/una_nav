package com.relevantidea.watchnav

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * The public Overpass API (OpenStreetMap data). One or two queries per route;
 * its usage policy asks for moderate use, which this is. The query names only
 * the area along the route.
 */
class OverpassClient(private val url: String = DEFAULT_URL) {

    class OverpassException(message: String) : IOException(message)

    companion object {
        const val DEFAULT_URL = "https://overpass-api.de/api/interpreter"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 120_000
        private const val USER_AGENT = "WatchNav/0.1 (watch route map)"
    }

    suspend fun query(query: String): String = withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            conn.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                val why = conn.errorStream?.bufferedReader()?.use { it.readText().take(200) }.orEmpty()
                throw OverpassException("Overpass HTTP $code ${why.replace('\n', ' ')}".trim())
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
