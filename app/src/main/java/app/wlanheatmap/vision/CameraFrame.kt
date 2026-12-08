package app.wlanheatmap.vision

import kotlin.math.floor
import kotlin.math.sqrt

/** Graustufenbild (Helligkeit 0..255) in Sensor-Ausrichtung. */
class GrayImage(val w: Int, val h: Int, val px: ByteArray) {
    fun at(x: Int, y: Int): Int = px[y * w + x].toInt() and 0xFF

    /** Bilinear interpoliert; NaN außerhalb. */
    fun sample(x: Float, y: Float): Float {
        if (x < 0f || y < 0f || x > w - 1.001f || y > h - 1.001f) return Float.NaN
        val x0 = floor(x).toInt()
        val y0 = floor(y).toInt()
        val fx = x - x0
        val fy = y - y0
        val a = at(x0, y0)
        val b = at(x0 + 1, y0)
        val c = at(x0, y0 + 1)
        val d = at(x0 + 1, y0 + 1)
        return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy
    }

    /** Halbe Auflösung (2×2-Mittel). */
    fun half(): GrayImage {
        val nw = w / 2
        val nh = h / 2
        val out = ByteArray(nw * nh)
        for (y in 0 until nh) for (x in 0 until nw) {
            val s = at(2 * x, 2 * y) + at(2 * x + 1, 2 * y) + at(2 * x, 2 * y + 1) + at(2 * x + 1, 2 * y + 1)
            out[y * nw + x] = (s / 4).toByte()
        }
        return GrayImage(nw, nh, out)
    }
}

/**
 * Lochkamera passend zu einem Bild ([fx], [fy], [cx], [cy] in Pixeln dieses Bilds) und ihre Lage
 * [m] (4×4 spaltenweise, Kamera → Welt). Kamera-Konvention wie ARCore/OpenGL: +X rechts, +Y oben,
 * Blick in −Z; Bild: u nach rechts, v nach unten.
 */
class PinholeView(val fx: Float, val fy: Float, val cx: Float, val cy: Float, val m: FloatArray) {
    val camX get() = m[12]
    val camY get() = m[13]
    val camZ get() = m[14]

    /** Weltpunkt -> Bildpunkt (u, v) in [out]; false, wenn hinter der Kamera. */
    fun project(x: Float, y: Float, z: Float, out: FloatArray): Boolean {
        // Welt -> Kamera: R^T (p - t)
        val px = x - m[12]
        val py = y - m[13]
        val pz = z - m[14]
        val cxv = m[0] * px + m[1] * py + m[2] * pz
        val cyv = m[4] * px + m[5] * py + m[6] * pz
        val czv = m[8] * px + m[9] * py + m[10] * pz
        if (czv > -0.05f) return false
        out[0] = cx + fx * cxv / -czv
        out[1] = cy - fy * cyv / -czv
        return true
    }

    /** Bildpunkt -> normierte Blickrichtung in Weltkoordinaten. */
    fun rayDir(u: Float, v: Float, out: FloatArray) {
        val lx = (u - cx) / fx
        val ly = -(v - cy) / fy
        val lz = -1f
        val wx = m[0] * lx + m[4] * ly + m[8] * lz
        val wy = m[1] * lx + m[5] * ly + m[9] * lz
        val wz = m[2] * lx + m[6] * ly + m[10] * lz
        val n = sqrt(wx * wx + wy * wy + wz * wz)
        out[0] = wx / n
        out[1] = wy / n
        out[2] = wz / n
    }

    /** Welt-Oben (0, 1, 0) in Kamerakoordinaten = zweite Zeile der Rotation. */
    fun upInCamera(out: FloatArray) {
        out[0] = m[1]
        out[1] = m[5]
        out[2] = m[9]
    }

    fun scaled(sx: Float, sy: Float) = PinholeView(fx * sx, fy * sy, cx * sx, cy * sy, m)
}

/** Zuverlässige ARCore-Tiefenwerte eines Bilds in normierten Bildkoordinaten (0..1). */
class DepthSamples(val u: FloatArray, val v: FloatArray, val d: FloatArray, val n: Int)
