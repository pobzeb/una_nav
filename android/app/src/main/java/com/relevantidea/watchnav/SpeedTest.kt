package com.relevantidea.watchnav

import kotlinx.coroutines.delay
import java.util.zip.CRC32
import kotlin.random.Random

/**
 * Spike: how fast a file reaches the watch over the BLE File Transfer Service.
 * Writes a test file in each mode (classic stop-and-wait, and the version 5
 * credit window when the watch has it) at Android's balanced and high
 * connection priority, checks every copy (the watch's CRC-32, or a read-back
 * on a version 4 watch), then deletes the file.
 */
class SpeedTest(private val fts: FtsClient, private val log: (String) -> Unit) {

    companion object {
        const val PATH = "${WatchFiles.FOLDER}/speedtest.bin"
        const val SIZE = 200 * 1024
        private const val SEED = 20261205
        private const val PRIORITY_SETTLE_MS = 1_000L

        fun kbPerSecond(bytes: Int, millis: Long): Double =
            if (millis <= 0) 0.0 else bytes / 1024.0 / (millis / 1000.0)
    }

    data class Result(val mode: String, val highPriority: Boolean, val millis: Long, val ok: Boolean, val note: String) {
        val kbPerSecond get() = kbPerSecond(SIZE, millis)
        override fun toString() =
            "%-9s %-8s %6.1f KB/s  %5.1f s  %s".format(
                mode, if (highPriority) "high" else "balanced", kbPerSecond, millis / 1000.0,
                if (ok) "OK $note".trim() else "FAILED $note",
            )
    }

    suspend fun run(): List<Result> {
        val data = Random(SEED).nextBytes(SIZE)
        val crc = CRC32().apply { update(data) }.value
        val fast = fts.protocolVersion >= FtsClient.FAST_TRANSFER_VERSION
        log("speed test: ${SIZE / 1024} KB, MTU ${fts.mtu}, FTS v${fts.protocolVersion}")

        val results = mutableListOf<Result>()
        for (high in listOf(false, true)) {
            fts.setHighPriority(high)
            delay(PRIORITY_SETTLE_MS)
            results += measure("classic", high, data, crc, fast) { fts.writeFile(PATH, data); "" }
            if (fast) {
                results += measure("windowed", high, data, crc, fast) {
                    val rewinds = fts.writeFileWindowed(PATH, data)
                    if (rewinds > 0) "($rewinds rewinds)" else ""
                }
            }
        }
        fts.setHighPriority(false)
        fts.delete(PATH)
        if (!fast) log("watch is FTS v${fts.protocolVersion}: no windowed writes to test")
        return results
    }

    private suspend fun measure(
        mode: String, high: Boolean, data: ByteArray, crc: Long, fast: Boolean, write: suspend () -> String,
    ): Result {
        val start = System.nanoTime()
        val note = try {
            write()
        } catch (e: Exception) {
            return Result(mode, high, (System.nanoTime() - start) / 1_000_000, false, e.message ?: "error")
                .also { log("speed: $it") }
        }
        val millis = (System.nanoTime() - start) / 1_000_000
        val ok = if (fast) {
            fts.digest(PATH) == (data.size to crc)
        } else {
            fts.readFile(PATH)?.contentEquals(data) == true
        }
        return Result(mode, high, millis, ok, note).also { log("speed: $it") }
    }
}
