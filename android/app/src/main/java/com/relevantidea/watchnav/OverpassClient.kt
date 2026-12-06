package com.relevantidea.watchnav

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder

/**
 * The public Overpass API (OpenStreetMap data): three queries per route, which
 * is moderate use. A query goes to the main server first. If it is busy (it
 * often queues or turns requests away) or does not answer with JSON, the next
 * server gets it; when all are busy it waits and goes round again, as the
 * servers ask. The query names only the area along the route.
 */
class OverpassClient(private val servers: List<String> = DEFAULT_SERVERS) {

    class OverpassException(message: String) : IOException(message)

    /** An answer and where it came from, for the log. */
    class Answer(val json: String, val server: String, val millis: Long)

    companion object {
        val DEFAULT_SERVERS = listOf(
            "https://overpass-api.de/api/interpreter",
            "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        )
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 90_000
        private const val USER_AGENT = "WatchNav/0.1 (watch route map)"
        /** Answers that mean "busy, ask elsewhere or later". */
        private val BUSY = setOf(429, 502, 503, 504)
        /** Waits before each further round over the servers (exponential backoff). */
        private val BACKOFF_MS = listOf(5_000L, 15_000L, 30_000L)

        /** Whether [body] looks like a JSON answer (an error page is HTML or XML). */
        fun isJson(body: String): Boolean = body.trimStart().startsWith("{")
    }

    suspend fun query(query: String): Answer {
        var last: Exception? = null
        val start = System.currentTimeMillis()
        for (round in 0..BACKOFF_MS.size) {
            if (round > 0) delay(BACKOFF_MS[round - 1])
            for (server in servers) {
                try {
                    val json = post(server, query)
                    if (isJson(json)) return Answer(json, host(server), System.currentTimeMillis() - start)
                    last = OverpassException("${host(server)}: not a JSON answer")
                } catch (e: SocketTimeoutException) {
                    last = OverpassException("${host(server)}: timed out")
                } catch (e: IOException) {
                    last = e   // busy, unreachable or refused: try the next server
                }
            }
        }
        throw last ?: OverpassException("no Overpass server")
    }

    private class BusyException(message: String) : IOException(message)

    private suspend fun post(server: String, query: String): String = withContext(Dispatchers.IO) {
        val conn = URL(server).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            conn.outputStream.use { it.write(("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code in BUSY) throw BusyException("${host(server)}: HTTP $code (busy)")
            if (code != HttpURLConnection.HTTP_OK) {
                val why = conn.errorStream?.bufferedReader()?.use { it.readText().take(200) }.orEmpty()
                throw OverpassException("${host(server)}: HTTP $code ${why.replace('\n', ' ')}".trim())
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun host(url: String) = URL(url).host
}
