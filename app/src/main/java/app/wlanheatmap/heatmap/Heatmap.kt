package app.wlanheatmap.heatmap

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.WifiSample
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class Bounds(val minX: Float, val minY: Float, val maxX: Float, val maxY: Float) {
    val width get() = maxX - minX
    val height get() = maxY - minY
}

/** Rasterisiertes Heatmap-Bild als ARGB-Pixel (transparent, wo keine Messung in der Nähe liegt). */
class HeatGrid(val width: Int, val height: Int, val pixels: IntArray, val bounds: Bounds)

object Heatmap {
    const val RSSI_BAD = -90
    const val RSSI_GOOD = -50

    /** Inverse Distance Weighting über alle Messungen im Radius [maxDistM]. */
    fun idw(samples: List<WifiSample>, x: Float, y: Float, maxDistM: Float = 4f): Float? {
        var wSum = 0.0
        var vSum = 0.0
        for (s in samples) {
            val dx = s.pos.x - x
            val dy = s.pos.y - y
            val d = sqrt(dx * dx + dy * dy)
            if (d > maxDistM) continue
            if (d < 0.05f) return s.rssiDbm.toFloat()
            val w = 1.0 / (d * d)
            wSum += w
            vSum += w * s.rssiDbm
        }
        return if (wSum == 0.0) null else (vSum / wSum).toFloat()
    }

    /** Rot (schlecht) -> Gelb -> Grün (gut), als ARGB. */
    fun colorFor(rssiDbm: Float, alpha: Int = 160): Int {
        val t = ((rssiDbm - RSSI_BAD) / (RSSI_GOOD - RSSI_BAD)).coerceIn(0f, 1f)
        val r: Int
        val g: Int
        if (t < 0.5f) {
            r = 230
            g = (200 * (t / 0.5f)).toInt()
        } else {
            r = (230 * (1f - (t - 0.5f) / 0.5f)).toInt()
            g = 200
        }
        return (alpha shl 24) or (r shl 16) or (g shl 8)
    }

    fun boundsOf(points: List<Vec2>, paddingM: Float = 1f): Bounds? {
        if (points.isEmpty()) return null
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in points) {
            minX = min(minX, p.x); minY = min(minY, p.y)
            maxX = max(maxX, p.x); maxY = max(maxY, p.y)
        }
        return Bounds(minX - paddingM, minY - paddingM, maxX + paddingM, maxY + paddingM)
    }

    fun render(samples: List<WifiSample>, bounds: Bounds, maxCells: Int = 200): HeatGrid {
        val cell = max(0.1f, max(bounds.width, bounds.height) / maxCells)
        val w = max(1, (bounds.width / cell).toInt())
        val h = max(1, (bounds.height / cell).toInt())
        val px = IntArray(w * h)
        for (j in 0 until h) {
            for (i in 0 until w) {
                val x = bounds.minX + (i + 0.5f) * cell
                val y = bounds.minY + (j + 0.5f) * cell
                val v = idw(samples, x, y)
                px[j * w + i] = if (v == null) 0 else colorFor(v)
            }
        }
        return HeatGrid(w, h, px, bounds)
    }
}
