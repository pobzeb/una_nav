package com.relevantidea.watchnav

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.roundToInt

/**
 * Draws map features into the watch's 64 colours: Android's Canvas with
 * anti-aliasing off, so every pixel is exactly one of the style's colours.
 * Same drawing as the reference renderer in tools/maptiles/maptiles.py.
 */
object MapRenderer {
    private const val CHANNEL_LEVEL = 85   // 8-bit step between the 4 levels of a 2-bit channel

    /**
     * Pixels (one colour 0..63 each, row order) of map pixels from ([left], [top]) at [mpp].
     * Map pixel (px, py) is centred on (px * mpp east, -py * mpp north) of the frame's origin.
     * [features] must be in drawing order.
     */
    fun render(features: List<MapFeature>, mpp: Double, left: Double, top: Double, width: Int, height: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.BLACK)
        val paint = Paint().apply { isAntiAlias = false; isDither = false; isFilterBitmap = false }
        val min = Metres(left * mpp - mpp, -(top + height) * mpp - mpp)
        val max = Metres((left + width) * mpp + mpp, -top * mpp + mpp)

        for (f in features) {
            if (!MapStyle.visible(f.maxMpp, mpp)) continue
            val line = f.line
            val grow = if (line != null) line.widthM else 0.0
            if (!f.overlaps(Metres(min.x - grow, min.y - grow), Metres(max.x + grow, max.y + grow))) continue
            val path = Path()
            for (part in f.parts) {
                part.forEachIndexed { i, p ->
                    val x = (p.x / mpp - left).toFloat()
                    val y = (-p.y / mpp - top).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                if (line == null) path.close()
            }
            if (line != null) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxOf(line.minPx, (line.widthM / mpp).roundToInt()).toFloat()
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                paint.color = argb(line.colour)
            } else {
                path.fillType = Path.FillType.EVEN_ODD
                paint.style = Paint.Style.FILL
                paint.color = argb(f.area!!.colour)
            }
            canvas.drawPath(path, paint)
        }

        val argb = IntArray(width * height)
        bitmap.getPixels(argb, 0, width, 0, 0, width, height)
        bitmap.recycle()
        return ByteArray(argb.size) { i -> toColour(argb[i]).toByte() }
    }

    private fun argb(colour: Int): Int =
        Color.rgb((colour and 3) * CHANNEL_LEVEL, (colour shr 2 and 3) * CHANNEL_LEVEL, (colour shr 4 and 3) * CHANNEL_LEVEL)

    /** The nearest of the 64 colours to an ARGB pixel. */
    fun toColour(argb: Int): Int {
        fun level(v: Int) = ((v + CHANNEL_LEVEL / 2) / CHANNEL_LEVEL).coerceIn(0, 3)
        return MapStyle.colour(level(argb shr 16 and 0xFF), level(argb shr 8 and 0xFF), level(argb and 0xFF))
    }
}
