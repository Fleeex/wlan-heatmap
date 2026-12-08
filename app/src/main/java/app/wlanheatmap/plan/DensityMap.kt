package app.wlanheatmap.plan

import kotlin.math.hypot

/** Geglättete Wanddichte in Weltkoordinaten (x, z). */
class DensityMap(
    val d: FloatArray,
    val w: Int,
    val h: Int,
    val originX: Float,
    val originZ: Float,
    val cellM: Float,
    /** Dichte, ab der eine Zelle als Wand gilt. */
    val threshold: Float,
) {
    fun at(x: Float, z: Float): Float {
        val i = ((x - originX) / cellM).toInt()
        val j = ((z - originZ) / cellM).toInt()
        return if (i in 0 until w && j in 0 until h) d[j * w + i] else 0f
    }

    /** Mittlere Dichte entlang der Strecke a→b, um [offset] Meter seitlich verschoben. */
    fun meanAlong(ax: Float, az: Float, bx: Float, bz: Float, offset: Float = 0f): Float {
        val len = hypot(bx - ax, bz - az)
        if (len < 1e-3f) return 0f
        val ux = (bx - ax) / len
        val uz = (bz - az) / len
        var sum = 0f
        var n = 0
        var t = 0f
        while (t <= len) {
            sum += at(ax + ux * t - uz * offset, az + uz * t + ux * offset)
            n++
            t += cellM
        }
        return sum / n
    }
}
