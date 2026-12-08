package app.wlanheatmap.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import app.wlanheatmap.plan.DepthModel
import java.nio.FloatBuffer
import kotlin.math.abs

/**
 * Robuste Skalierung der relativen KI-Tiefe auf Meter.
 * Depth Anything liefert eine relative inverse Tiefe p (größer = näher), bis auf Maßstab und
 * Verschiebung: 1/d ≈ a·p + b. a und b werden per kleinsten Quadraten aus zuverlässigen
 * ARCore-Tiefenwerten geschätzt, Ausreißer (> 2,5 × MAD) werden verworfen und neu geschätzt.
 */
object ScaleFit {
    data class Fit(val a: Float, val b: Float, val inliers: Int, val relError: Float)

    fun fit(pred: FloatArray, invDepth: FloatArray, n: Int, minPoints: Int = 30): Fit? {
        if (n < minPoints) return null
        var use = BooleanArray(n) { true }
        var a = 0.0
        var b = 0.0
        repeat(3) {
            var sw = 0.0; var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
            for (i in 0 until n) if (use[i]) {
                val x = pred[i].toDouble()
                val y = invDepth[i].toDouble()
                sw += 1; sx += x; sy += y; sxx += x * x; sxy += x * y
            }
            if (sw < minPoints) return null
            val det = sw * sxx - sx * sx
            if (abs(det) < 1e-12) return null
            a = (sw * sxy - sx * sy) / det
            b = (sy - a * sx) / sw
            val res = DoubleArray(n) { abs(invDepth[it] - (a * pred[it] + b)) }
            val sorted = res.filterIndexed { i, _ -> use[i] }.sorted()
            val mad = sorted[sorted.size / 2].coerceAtLeast(1e-6)
            use = BooleanArray(n) { res[it] <= 2.5 * mad * 1.4826 }
        }
        if (a <= 0) return null // KI und Messung widersprechen sich (näher ≠ größer)
        var inl = 0
        var err = 0.0
        for (i in 0 until n) if (use[i]) {
            inl++
            val d = 1.0 / invDepth[i]
            val dp = 1.0 / (a * pred[i] + b)
            err += abs(dp - d) / d
        }
        if (inl < minPoints) return null
        return Fit(a.toFloat(), b.toFloat(), inl, (err / inl).toFloat())
    }
}

/** Wandpunkte aus einem skalierten KI-Tiefenbild (gleiche Regeln wie für echte Tiefe: Normalen, Höhenband). */
object MonoDepthGeometry {
    class Points(val xz: FloatArray, val weights: FloatArray, val sigmas: FloatArray, val n: Int, val worldY: FloatArray)

    private const val STEP = 3
    private const val WEIGHT_FACTOR = 0.35f // KI-Tiefe zählt weniger als gemessene Tiefe

    /** Unsicherheit der KI-Tiefe: grob doppelt so groß wie bei gemessener Tiefe plus relativer Fehler der Skalierung. */
    fun sigmaM(d: Float, relError: Float) = 0.04f + 0.03f * d * d + relError * d

    fun points(
        pred: FloatArray, gw: Int, gh: Int, fit: ScaleFit.Fit, view: PinholeView,
        floorY: Float, ceilingY: Float?,
    ): Points {
        val cap = (gw / STEP + 1) * (gh / STEP + 1)
        val wx = FloatArray(gw * gh)
        val wy = FloatArray(gw * gh)
        val wz = FloatArray(gw * gh)
        val dd = FloatArray(gw * gh)
        val dir = FloatArray(3)
        for (v in 0 until gh) for (u in 0 until gw) {
            val k = v * gw + u
            val inv = fit.a * pred[k] + fit.b
            if (inv <= 0.2f || inv > 3.4f) continue // 0,3 … 5 m
            val d = 1f / inv
            view.rayDir(u + 0.5f, v + 0.5f, dir)
            // KI-Tiefe ist Abstand entlang der optischen Achse: auf Strahllänge umrechnen
            val lx = (u + 0.5f - view.cx) / view.fx
            val ly = (v + 0.5f - view.cy) / view.fy
            val len = d * kotlin.math.sqrt(1 + lx * lx + ly * ly)
            wx[k] = view.camX + dir[0] * len
            wy[k] = view.camY + dir[1] * len
            wz[k] = view.camZ + dir[2] * len
            dd[k] = d
        }
        val xz = FloatArray(2 * cap)
        val ws = FloatArray(cap)
        val ss = FloatArray(cap)
        val ys = FloatArray(cap)
        var n = 0
        val maxH = ceilingY?.let { minOf(2.4f, it - floorY - 0.2f) } ?: 2.4f
        for (v in STEP until gh - STEP step STEP) for (u in STEP until gw - STEP step STEP) {
            val k = v * gw + u
            val d = dd[k]
            if (d == 0f) continue
            val h = wy[k] - floorY
            if (h < 0.5f || h > maxH) continue
            val l = k - STEP
            val r = k + STEP
            val up = k - STEP * gw
            val dn = k + STEP * gw
            if (dd[l] == 0f || dd[r] == 0f || dd[up] == 0f || dd[dn] == 0f) continue
            if (DepthModel.isDiscontinuous(d, dd[l]) || DepthModel.isDiscontinuous(d, dd[r]) ||
                DepthModel.isDiscontinuous(d, dd[up]) || DepthModel.isDiscontinuous(d, dd[dn])
            ) continue
            val ny = DepthModel.verticalComponent(
                wx[l], wy[l], wz[l], wx[r], wy[r], wz[r],
                wx[up], wy[up], wz[up], wx[dn], wy[dn], wz[dn],
            ) ?: continue
            if (ny > DepthModel.MAX_VERTICAL_NORMAL) continue
            if (n >= cap) break
            xz[2 * n] = wx[k]
            xz[2 * n + 1] = wz[k]
            ws[n] = WEIGHT_FACTOR * DepthModel.weight(d, 255) * STEP * STEP / 9f
            ss[n] = sigmaM(d, fit.relError)
            ys[n] = wy[k]
            n++
        }
        return Points(xz, ws, ss, n, ys)
    }
}

/** Führt Depth Anything V2 Small (ONNX) aus. Eingabe: RGB in Sensor-Ausrichtung, [WIDTH]×[HEIGHT]. */
class MonoDepthRunner private constructor(private val env: OrtEnvironment, private val session: OrtSession) {
    /** Relative inverse Tiefe, [HEIGHT]×[WIDTH], oder null. */
    fun run(chw: FloatArray): FloatArray? = try {
        val name = session.inputNames.first()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1, 3, HEIGHT.toLong(), WIDTH.toLong())).use { t ->
            session.run(mapOf(name to t)).use { r ->
                val out = r.get(0) as OnnxTensor
                val buf = out.floatBuffer
                if (buf.remaining() < WIDTH * HEIGHT) null else FloatArray(WIDTH * HEIGHT).also { buf.get(it) }
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "KI-Tiefe fehlgeschlagen", e)
        null
    }

    fun close() = session.close()

    companion object {
        private const val TAG = "MonoDepth"
        const val MODEL_ASSET = "depth_anything_v2_small.onnx"
        // Vielfache von 14 (ViT-Patchgröße), Seitenverhältnis 4:3 wie das Kamerabild
        const val WIDTH = 252
        const val HEIGHT = 182

        fun create(context: Context): MonoDepthRunner? = try {
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2) }
            MonoDepthRunner(env, env.createSession(bytes, opts))
        } catch (e: Exception) {
            Log.w(TAG, "KI-Tiefenmodell nicht verfügbar: ${e.message}")
            null
        }
    }
}
