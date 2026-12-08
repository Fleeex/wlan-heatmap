package app.wlanheatmap.vision

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.sqrt

/** Gespeichertes Schlüsselbild für Stereo mit großer Basis. */
class Keyframe(val img: GrayImage, val view: PinholeView)

/** Wählt Schlüsselbilder aus: neues Bild, wenn ≥ 0,4 m bewegt oder ≥ 20° gedreht. Höchstens [max]. */
class KeyframeStore(private val max: Int = 40) {
    private val frames = ArrayList<Keyframe>()

    @Synchronized
    fun offer(kf: Keyframe): Boolean {
        val last = frames.lastOrNull()
        if (last != null) {
            val moved = hypot(kf.view.camX - last.view.camX, kf.view.camZ - last.view.camZ)
            val dot = (kf.view.m[8] * last.view.m[8] + kf.view.m[9] * last.view.m[9] + kf.view.m[10] * last.view.m[10]).coerceIn(-1f, 1f)
            val turned = Math.toDegrees(acos(dot).toDouble())
            if (moved < 0.4f && turned < 20.0) return false
        }
        frames += kf
        if (frames.size > max) frames.removeAt(0)
        return true
    }

    @Synchronized
    fun snapshot(): List<Keyframe> = frames.toList()

    @Synchronized
    fun clear() = frames.clear()

    val size: Int @Synchronized get() = frames.size
}

/**
 * Stereo mit großer Basis per Ebenen-Durchlauf (Plane-Sweep): Für eine Wandhypothese werden Punkte
 * auf der Wandfläche (Raster entlang der Wand × Höhen) in alle Schlüsselbilder projiziert, die sie
 * sehen. Liegt die Hypothese richtig, zeigen alle Bilder an diesen Stellen dasselbe Muster – die
 * normierte Kreuzkorrelation (NCC) zwischen den Ansichten ist hoch. Die Wand wird quer verschoben
 * (±30 cm), die Lage mit der besten, deutlich ausgeprägten Übereinstimmung gewinnt.
 * Normierung je Bild macht das unabhängig von Belichtungsunterschieden. Ansichten ohne Struktur
 * (weiße Fläche) werden übersprungen – dort hilft Stereo grundsätzlich nicht.
 */
object PlaneSweep {
    data class Result(val wall: Wall, val offsetM: Float, val score: Float, val sharpness: Float, val views: Int)

    private const val MAX_OFFSET_M = 0.3f
    private const val STEP_M = 0.02f
    private const val ALONG = 16
    private val HEIGHTS = floatArrayOf(0.8f, 1.05f, 1.3f, 1.55f, 1.8f)
    private const val MIN_STD = 3f
    private const val MIN_BASELINE_M = 0.3f
    private const val MIN_SCORE = 0.55f
    private const val MIN_SHARPNESS = 0.2f

    fun refine(wall: Wall, floorY: Float, keyframes: List<Keyframe>): Result? {
        val len = hypot(wall.b.x - wall.a.x, wall.b.y - wall.a.y)
        if (len < 0.8f || keyframes.size < 2) return null
        val ux = (wall.b.x - wall.a.x) / len
        val uz = (wall.b.y - wall.a.y) / len
        val nx = -uz
        val nz = ux
        val samples = ALONG * HEIGHTS.size
        val uv = FloatArray(2)

        // Nur Ansichten, die die Wand frontal genug sehen (nicht streifend)
        val views = keyframes.filter { kf ->
            val mx = (wall.a.x + wall.b.x) / 2 - kf.view.camX
            val mz = (wall.a.y + wall.b.y) / 2 - kf.view.camZ
            val dist = hypot(mx, mz)
            dist in 0.5f..6f && abs((mx * nx + mz * nz) / dist) > 0.35f
        }
        if (views.size < 2) return null

        val scores = ArrayList<Pair<Float, Float>>()
        var bestViews = 0
        var off = -MAX_OFFSET_M
        while (off <= MAX_OFFSET_M + 1e-6f) {
            val vecs = ArrayList<Pair<Keyframe, FloatArray>>()
            for (kf in views) {
                val vec = FloatArray(samples)
                var ok = true
                var s = 0
                loop@ for (i in 0 until ALONG) {
                    val t = len * (0.1f + 0.8f * i / (ALONG - 1))
                    val x = wall.a.x + ux * t + nx * off
                    val z = wall.a.y + uz * t + nz * off
                    for (hgt in HEIGHTS) {
                        if (!kf.view.project(x, floorY + hgt, z, uv)) { ok = false; break@loop }
                        val g = kf.img.sample(uv[0], uv[1])
                        if (g.isNaN()) { ok = false; break@loop }
                        vec[s++] = g
                    }
                }
                if (ok && normalize(vec)) vecs += kf to vec
            }
            var sum = 0f
            var pairs = 0
            for (i in vecs.indices) for (j in i + 1 until vecs.size) {
                val a = vecs[i].first.view
                val b = vecs[j].first.view
                if (hypot(a.camX - b.camX, a.camZ - b.camZ) < MIN_BASELINE_M) continue
                sum += dot(vecs[i].second, vecs[j].second) / samples
                pairs++
            }
            if (pairs > 0) {
                scores += off to sum / pairs
                if (vecs.size > bestViews) bestViews = vecs.size
            }
            off += STEP_M
        }
        if (scores.size < 5) return null
        val best = scores.maxBy { it.second }
        val median = scores.map { it.second }.sorted()[scores.size / 2]
        val sharp = best.second - median
        if (best.second < MIN_SCORE || sharp < MIN_SHARPNESS) return null
        val o = best.first
        val shifted = Wall(Vec2(wall.a.x + nx * o, wall.a.y + nz * o), Vec2(wall.b.x + nx * o, wall.b.y + nz * o))
        return Result(shifted, o, best.second, sharp, bestViews)
    }

    /** Mittelwert 0, Länge √n; false bei zu wenig Struktur. */
    private fun normalize(v: FloatArray): Boolean {
        var mean = 0f
        for (x in v) mean += x
        mean /= v.size
        var vs = 0f
        for (i in v.indices) {
            v[i] -= mean
            vs += v[i] * v[i]
        }
        val std = sqrt(vs / v.size)
        if (std < MIN_STD) return false
        for (i in v.indices) v[i] /= std
        return true
    }

    private fun dot(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }
}
