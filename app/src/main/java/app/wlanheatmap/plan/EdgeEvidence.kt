package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/** Wahrscheinliche senkrechte Kante (Raumecke, Türzarge …) im Grundriss. */
data class CornerPeak(val pos: Vec2, val strength: Float)

/**
 * Triangulation senkrechter Kanten aus Blickrichtungen (von oben gesehen).
 * Jede im Bild gefundene senkrechte Kante ist eine Blickrichtung vom Kamerastandort aus; sie
 * stimmt für alle Zellen entlang dieses Strahls. Wo sich Strahlen aus verschiedenen Richtungen
 * schneiden, steht die Kante. Gezählt wird nur, was aus mindestens zwei Richtungen bestätigt ist:
 * Wert = Summe aller Stimmen − Stimmen der stärksten Richtung.
 */
class EdgeEvidence(val cellM: Float = 0.1f, private val size: Int = 400) {
    private val dirs = DIR_BINS
    private val votes = FloatArray(size * size * dirs)
    private val half = size / 2

    @Volatile
    var version = 0
        private set

    @Volatile
    var bearings = 0
        private set

    private fun index(v: Float) = floor(v / cellM).toInt() + half

    @Synchronized
    fun addBearing(ox: Float, oz: Float, dx: Float, dz: Float, weight: Float, maxDistM: Float = 6f) {
        val l = hypot(dx, dz)
        if (l < 1e-4f) return
        val ux = dx / l
        val uz = dz / l
        var a = atan2(uz.toDouble(), ux.toDouble())
        if (a < 0) a += 2 * PI
        val bin = ((a / (2 * PI)) * dirs).toInt().coerceIn(0, dirs - 1)
        var d = 0.3f
        var lastI = -1
        var lastJ = -1
        while (d < maxDistM) {
            val i = index(ox + ux * d)
            val j = index(oz + uz * d)
            if ((i != lastI || j != lastJ) && i in 0 until size && j in 0 until size) {
                votes[(j * size + i) * dirs + bin] += weight
            }
            lastI = i
            lastJ = j
            d += cellM * 0.5f
        }
        bearings++
        version++
    }

    /** Ecken-Kandidaten: lokale Maxima der Mehr-Richtungs-Stimmen. */
    @Synchronized
    fun peaks(minScore: Float = 2f, max: Int = 80): List<CornerPeak> {
        val score = FloatArray(size * size)
        for (k in 0 until size * size) {
            var sum = 0f
            var top = 0f
            val base = k * dirs
            for (b in 0 until dirs) {
                val v = votes[base + b]
                sum += v
                if (v > top) top = v
            }
            score[k] = sum - top
        }
        val out = ArrayList<CornerPeak>()
        for (j in 2 until size - 2) {
            for (i in 2 until size - 2) {
                val v = score[j * size + i]
                if (v < minScore) continue
                var isMax = true
                loop@ for (dj in -2..2) for (di in -2..2) {
                    if ((di != 0 || dj != 0) && score[(j + dj) * size + (i + di)] > v) { isMax = false; break@loop }
                }
                if (!isMax) continue
                // Schwerpunkt der 3×3-Umgebung für Sub-Zellen-Genauigkeit
                var sw = 0f
                var sx = 0f
                var sz = 0f
                for (dj in -1..1) for (di in -1..1) {
                    val w = score[(j + dj) * size + (i + di)]
                    sw += w
                    sx += w * (i + di - half + 0.5f) * cellM
                    sz += w * (j + dj - half + 0.5f) * cellM
                }
                out += CornerPeak(Vec2(sx / sw, sz / sw), v)
            }
        }
        return out.sortedByDescending { it.strength }.take(max)
    }

    @Synchronized
    fun clear() {
        votes.fill(0f)
        bearings = 0
        version++
    }

    companion object {
        const val DIR_BINS = 12

        /** Anziehung eines Punkts durch die nächste Ecken-Spitze (0..1). */
        fun attraction(p: Vec2, peaks: List<CornerPeak>, sigmaM: Float = 0.08f, s0: Float = 4f): Float {
            var best = 0f
            for (pk in peaks) {
                val d = hypot(p.x - pk.pos.x, p.y - pk.pos.y)
                if (d > 4 * sigmaM) continue
                val a = exp(-(d * d) / (2 * sigmaM * sigmaM)) * (pk.strength / (pk.strength + s0))
                best = max(best, a)
            }
            return best
        }
    }
}
