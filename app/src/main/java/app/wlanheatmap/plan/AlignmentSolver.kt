package app.wlanheatmap.plan

import app.wlanheatmap.model.Transform2
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/** Ergebnis einer Ausrichtung: [transform] bildet Sitzungs- auf Etagen-Koordinaten ab. */
data class AlignResult(val transform: Transform2, val inlierShare: Float, val points: Int)

/**
 * Richtet eine neue Scan-Sitzung auf eine gespeicherte Etage aus (ARCore beginnt jede Sitzung
 * in einem neuen Koordinatensystem). Beide Wanddichten werden auf 10-cm-Zellen vergröbert; dann
 *  1. für jede Drehung (3°-Schritte) per Abstimmung die wahrscheinlichste Verschiebung suchen,
 *  2. die besten, deutlich verschiedenen Drehungen fein nachjustieren,
 *  3. nach Anteil der Sitzungs-Wandzellen bewerten, die auf eine gespeicherte Wandzelle fallen.
 * Mehrere Lösungen werden zurückgegeben, weil Räume symmetrisch sein können (z. B. 180°).
 */
object AlignmentSolver {
    private const val CELL = 0.1f
    private const val MAX_POINTS = 220
    private const val ROT_STEP_DEG = 3.0
    private const val CANDIDATES = 5
    private const val MIN_SEPARATION_DEG = 20.0

    class Points(val x: FloatArray, val z: FloatArray, val w: FloatArray) {
        val size get() = x.size
    }

    /** Starke Wandzellen (vergröbert) aus Zellen mit Treffern/freiem Raum. */
    fun strongPoints(xs: FloatArray, zs: FloatArray, hits: FloatArray, free: FloatArray, max: Int = MAX_POINTS): Points {
        val agg = HashMap<Long, Float>()
        for (i in xs.indices) {
            val h = hits[i]
            if (h <= 0f) continue
            val score = h * h / (h + 0.3f * free[i])
            val k = key(cell(xs[i]), cell(zs[i]))
            agg[k] = (agg[k] ?: 0f) + score
        }
        if (agg.isEmpty()) return Points(FloatArray(0), FloatArray(0), FloatArray(0))
        val sorted = agg.values.sorted()
        val p95 = sorted[((sorted.size - 1) * 0.95f).toInt()]
        val top = agg.entries.filter { it.value >= 0.3f * p95 }.sortedByDescending { it.value }.take(max)
        return Points(
            FloatArray(top.size) { (kx(top[it].key) + 0.5f) * CELL },
            FloatArray(top.size) { (kz(top[it].key) + 0.5f) * CELL },
            FloatArray(top.size) { 1f },
        )
    }

    fun strongPoints(s: EvidenceSnapshot, max: Int = MAX_POINTS): Points {
        val n = s.w * s.h
        val xs = FloatArray(n) { s.originX + (it % s.w + 0.5f) * s.cellM }
        val zs = FloatArray(n) { s.originZ + (it / s.w + 0.5f) * s.cellM }
        return strongPoints(xs, zs, s.hits, s.free, max)
    }

    fun strongPoints(cells: List<EvidenceCell>, max: Int = MAX_POINTS): Points = strongPoints(
        FloatArray(cells.size) { cells[it].x },
        FloatArray(cells.size) { cells[it].z },
        FloatArray(cells.size) { cells[it].hits },
        FloatArray(cells.size) { cells[it].free },
        max,
    )

    /** Lösungen, beste zuerst. Leer, wenn zu wenig Daten vorliegen. */
    fun solve(ref: Points, cur: Points): List<AlignResult> {
        if (ref.size < 20 || cur.size < 20) return emptyList()
        val refSet = HashSet<Long>(ref.size * 2)
        for (i in 0 until ref.size) refSet += key(cell(ref.x[i]), cell(ref.z[i]))

        // 1. Grobsuche: für jede Drehung die Verschiebung mit den meisten Paar-Stimmen
        data class Coarse(val rotDeg: Double, val tx: Float, val tz: Float, val votes: Int)
        val coarse = ArrayList<Coarse>()
        val acc = HashMap<Long, Int>(cur.size * ref.size / 4)
        var rot = 0.0
        while (rot < 360.0) {
            val a = Math.toRadians(rot)
            val c = cos(a).toFloat()
            val s = sin(a).toFloat()
            acc.clear()
            var bestK = 0L
            var bestV = 0
            for (i in 0 until cur.size) {
                val px = c * cur.x[i] - s * cur.z[i]
                val pz = s * cur.x[i] + c * cur.z[i]
                for (j in 0 until ref.size) {
                    val k = key(((ref.x[j] - px) / CELL).roundToInt(), ((ref.z[j] - pz) / CELL).roundToInt())
                    val v = (acc[k] ?: 0) + 1
                    acc[k] = v
                    if (v > bestV) {
                        bestV = v
                        bestK = k
                    }
                }
            }
            coarse += Coarse(rot, kx(bestK) * CELL, kz(bestK) * CELL, bestV)
            rot += ROT_STEP_DEG
        }

        // 2. Beste, deutlich verschiedene Drehungen fein nachjustieren
        val picked = ArrayList<Coarse>()
        for (cand in coarse.sortedByDescending { it.votes }) {
            if (picked.none { angleDiff(it.rotDeg, cand.rotDeg) < MIN_SEPARATION_DEG }) picked += cand
            if (picked.size >= CANDIDATES) break
        }
        return picked.map { refine(it.rotDeg, it.tx, it.tz, cur, refSet) }.sortedByDescending { it.inlierShare }
    }

    private fun refine(rotDeg: Double, tx0: Float, tz0: Float, cur: Points, refSet: Set<Long>): AlignResult {
        var best = AlignResult(Transform2(Math.toRadians(rotDeg).toFloat(), tx0, tz0), 0f, cur.size)
        var r = rotDeg - ROT_STEP_DEG
        while (r <= rotDeg + ROT_STEP_DEG + 1e-9) {
            val a = Math.toRadians(r).toFloat()
            var dx = -0.2f
            while (dx <= 0.2001f) {
                var dz = -0.2f
                while (dz <= 0.2001f) {
                    val t = Transform2(a, tx0 + dx, tz0 + dz)
                    val share = inlierShare(t, cur, refSet)
                    if (share > best.inlierShare) best = AlignResult(t, share, cur.size)
                    dz += 0.05f
                }
                dx += 0.05f
            }
            r += 0.5
        }
        return best
    }

    private fun inlierShare(t: Transform2, cur: Points, refSet: Set<Long>): Float {
        val c = cos(t.angleRad)
        val s = sin(t.angleRad)
        var inl = 0
        for (i in 0 until cur.size) {
            val x = c * cur.x[i] - s * cur.z[i] + t.tx
            val z = s * cur.x[i] + c * cur.z[i] + t.tz
            val ix = cell(x)
            val iz = cell(z)
            if (refSet.contains(key(ix, iz)) || refSet.contains(key(ix + 1, iz)) || refSet.contains(key(ix - 1, iz)) ||
                refSet.contains(key(ix, iz + 1)) || refSet.contains(key(ix, iz - 1))
            ) {
                inl++
            }
        }
        return inl.toFloat() / max(1, cur.size)
    }

    /** Ist die beste Lösung eindeutig und gut genug, um sie automatisch zu übernehmen? */
    fun isConfident(results: List<AlignResult>): Boolean {
        val best = results.firstOrNull() ?: return false
        if (best.points < 60 || best.inlierShare < 0.5f) return false
        val second = results.getOrNull(1) ?: return true
        return second.inlierShare <= 0.85f * best.inlierShare
    }

    private fun angleDiff(a: Double, b: Double): Double {
        val d = abs(a - b) % 360.0
        return if (d > 180) 360 - d else d
    }

    private fun cell(v: Float) = floor(v / CELL).toInt()
    private fun key(i: Int, j: Int): Long = (i.toLong() shl 32) or (j.toLong() and 0xFFFFFFFFL)
    private fun kx(k: Long) = (k shr 32).toInt()
    private fun kz(k: Long) = k.toInt()
}
