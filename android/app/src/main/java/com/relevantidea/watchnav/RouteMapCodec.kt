package com.relevantidea.watchnav

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * routemap.bin, the map sent to the watch with each route (docs/watch-files.md):
 * a header, a 240 x 240 overview record and a pack of close-up tile records.
 * Byte-for-byte the same as tools/maptiles/maptiles.py and what the watch's
 * MapTiles.hpp reads.
 */
object RouteMapCodec {
    const val HEADER_SIZE = 44
    private const val PACK_HEADER_SIZE = 20
    private const val INDEX_ENTRY = 4
    private const val CODE_SHORT_RUN = 0x40
    private const val CODE_LONG_RUN = 0x80
    private const val LONG_RUN_UNIT = 64
    private const val LONG_RUN_MAX_UNITS = 64
    private const val MAX_COLOUR = 0x3F

    /** A tile record: "NVT1", width, height, then the run-length coded [pixels] (one colour 0..63 each). */
    fun encodeTile(pixels: ByteArray, width: Int, height: Int): ByteArray {
        require(pixels.size == width * height) { "pixel count does not match the size" }
        val out = ByteArrayOutputStream(pixels.size / 4 + 16)
        out.write(byteArrayOf('N'.code.toByte(), 'V'.code.toByte(), 'T'.code.toByte(), '1'.code.toByte()))
        out.write(le16(width)); out.write(le16(height))
        var i = 0
        while (i < pixels.size) {
            val c = pixels[i].toInt() and 0xFF
            require(c <= MAX_COLOUR) { "colour $c is not 6-bit" }
            var j = i + 1
            while (j < pixels.size && pixels[j].toInt() and 0xFF == c) j++
            out.write(c)
            var more = j - i - 1
            while (more >= LONG_RUN_UNIT) {
                val units = minOf(more / LONG_RUN_UNIT, LONG_RUN_MAX_UNITS)
                out.write(CODE_LONG_RUN or (units - 1))
                more -= units * LONG_RUN_UNIT
            }
            if (more > 0) out.write(CODE_SHORT_RUN or (more - 1))
            i = j
        }
        return out.toByteArray()
    }

    /** A pack of tile [records] keyed by (col, row): header, index (0 = no tile), records. */
    fun encodePack(records: Map<Pair<Int, Int>, ByteArray>, tileSize: Int): ByteArray {
        require(records.isNotEmpty())
        val col0 = records.keys.minOf { it.first }
        val row0 = records.keys.minOf { it.second }
        val cols = records.keys.maxOf { it.first } - col0 + 1
        val rows = records.keys.maxOf { it.second } - row0 + 1
        require(cols <= 0xFFFF && rows <= 0xFFFF) { "grid too large" }
        val header = le(PACK_HEADER_SIZE).put('N'.code.toByte()).put('V'.code.toByte()).put('P'.code.toByte())
            .put('1'.code.toByte()).putShort(tileSize.toShort()).putShort(0).putInt(col0).putInt(row0)
            .putShort(cols.toShort()).putShort(rows.toShort())
        val index = le(INDEX_ENTRY * cols * rows)
        val body = ByteArrayOutputStream()
        var offset = PACK_HEADER_SIZE + INDEX_ENTRY * cols * rows
        for (row in row0 until row0 + rows) {
            for (col in col0 until col0 + cols) {
                val r = records[col to row]
                if (r == null) {
                    index.putInt(0)
                } else {
                    index.putInt(offset + body.size())
                    body.write(r)
                }
            }
        }
        return header.array() + index.array() + body.toByteArray()
    }

    /** The overview: its centre (microdegrees), its scale in mm per pixel, and its 240 x 240 record. */
    class Overview(val latE6: Int, val lonE6: Int, val mmPerPixel: Int, val record: ByteArray)

    /** The whole file. [pack] and [overview] may be missing. */
    fun encodeRouteMap(
        routeId: Long, originLatE6: Int, originLonE6: Int, metresPerPixel: Int,
        overview: Overview?, pack: ByteArray?,
    ): ByteArray {
        val overviewOffset = if (overview != null) HEADER_SIZE else 0
        val packOffset = if (pack != null) HEADER_SIZE + (overview?.record?.size ?: 0) else 0
        val size = HEADER_SIZE + (overview?.record?.size ?: 0) + (pack?.size ?: 0)
        val header = le(HEADER_SIZE).put('N'.code.toByte()).put('V'.code.toByte()).put('R'.code.toByte())
            .put('1'.code.toByte())
            .putInt(routeId.toInt())          // uint32 on the wire
            .putInt(originLatE6).putInt(originLonE6)
            .putShort(metresPerPixel.toShort()).putShort(0)
            .putInt(overview?.latE6 ?: 0).putInt(overview?.lonE6 ?: 0).putInt(overview?.mmPerPixel ?: 0)
            .putInt(overviewOffset).putInt(packOffset).putInt(size)
        return header.array() + (overview?.record ?: ByteArray(0)) + (pack ?: ByteArray(0))
    }

    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    private fun le16(v: Int) = byteArrayOf((v and 0xFF).toByte(), (v shr 8 and 0xFF).toByte())
}
