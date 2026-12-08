package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import kotlin.math.abs
import kotlin.math.sqrt

/** 4x4-Matrizen, spaltenweise (wie OpenGL/ARCore). */
object Mat4 {
    fun toDouble(m: FloatArray) = DoubleArray(16) { m[it].toDouble() }

    /** a * b */
    fun multiply(a: DoubleArray, b: DoubleArray): DoubleArray {
        val r = DoubleArray(16)
        for (c in 0 until 4) for (row in 0 until 4) {
            var s = 0.0
            for (k in 0 until 4) s += a[k * 4 + row] * b[c * 4 + k]
            r[c * 4 + row] = s
        }
        return r
    }

    fun invert(m: DoubleArray): DoubleArray? {
        val a = Array(4) { r -> DoubleArray(8) { c -> if (c < 4) m[c * 4 + r] else if (c - 4 == r) 1.0 else 0.0 } }
        for (i in 0 until 4) {
            var pivot = i
            for (r in i + 1 until 4) if (abs(a[r][i]) > abs(a[pivot][i])) pivot = r
            if (abs(a[pivot][i]) < 1e-12) return null
            val tmp = a[i]; a[i] = a[pivot]; a[pivot] = tmp
            val d = a[i][i]
            for (c in 0 until 8) a[i][c] /= d
            for (r in 0 until 4) {
                if (r == i) continue
                val f = a[r][i]
                if (f != 0.0) for (c in 0 until 8) a[r][c] -= f * a[i][c]
            }
        }
        val out = DoubleArray(16)
        for (r in 0 until 4) for (c in 0 until 4) out[c * 4 + r] = a[r][c + 4]
        return out
    }

    /** Weltpunkt -> NDC (x, y). Null, wenn der Punkt hinter der Kamera liegt. */
    fun projectToNdc(viewProj: DoubleArray, x: Double, y: Double, z: Double): DoubleArray? {
        val v = DoubleArray(4) { r -> viewProj[r] * x + viewProj[4 + r] * y + viewProj[8 + r] * z + viewProj[12 + r] }
        if (v[3] <= 1e-9) return null
        return doubleArrayOf(v[0] / v[3], v[1] / v[3])
    }
}

/** Strahl im Weltraum; [dx],[dy],[dz] ist normiert, Parameter t entspricht Metern. */
data class Ray(
    val ox: Double, val oy: Double, val oz: Double,
    val dx: Double, val dy: Double, val dz: Double,
) {
    /** Schnitt mit der waagerechten Ebene y = [planeY] als Punkt der Draufsicht (x, z). */
    fun hitHorizontalPlane(planeY: Double, minDistM: Double = 0.2, maxDistM: Double = 15.0): Vec2? {
        if (abs(dy) < 1e-6) return null
        val t = (planeY - oy) / dy
        if (t < minDistM || t > maxDistM) return null
        return Vec2((ox + t * dx).toFloat(), (oz + t * dz).toFloat())
    }
}

/** Erzeugt Strahlen aus Bildschirmkoordinaten (NDC) für eine feste Kameraansicht. */
class ViewRays(viewProj: DoubleArray) {
    private val inverse = Mat4.invert(viewProj)

    fun ray(ndcX: Double, ndcY: Double): Ray? {
        val m = inverse ?: return null
        val n = unproject(m, ndcX, ndcY, -1.0) ?: return null
        val f = unproject(m, ndcX, ndcY, 1.0) ?: return null
        val dx = f[0] - n[0]
        val dy = f[1] - n[1]
        val dz = f[2] - n[2]
        val len = sqrt(dx * dx + dy * dy + dz * dz)
        if (len < 1e-9) return null
        return Ray(n[0], n[1], n[2], dx / len, dy / len, dz / len)
    }

    private fun unproject(m: DoubleArray, x: Double, y: Double, z: Double): DoubleArray? {
        val v = DoubleArray(4) { r -> m[r] * x + m[4 + r] * y + m[8 + r] * z + m[12 + r] }
        if (abs(v[3]) < 1e-12) return null
        return doubleArrayOf(v[0] / v[3], v[1] / v[3], v[2] / v[3])
    }
}
