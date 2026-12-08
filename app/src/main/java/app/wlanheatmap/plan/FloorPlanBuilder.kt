package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Wandübernahme in den Grundriss:
 *  1. [fitLines]: RANSAC-Linienerkennung auf Wandpunkten aus der Tiefenkamera
 *  2. [refine]: Rechtwinkel-Snap, Zusammenführen von Doppelungen, Ecken schließen
 */
object FloorPlanBuilder {
    private const val INLIER_M = 0.05f
    private const val INLIER_NN_M = 0.08f
    private const val MIN_INLIERS = 20
    private const val MIN_WALL_M = 0.6f
    private const val GAP_M = 0.3f
    private const val MAX_LINES = 40
    private const val TRIALS = 200
    private const val SNAP_RAD = 15.0 * PI / 180.0
    private const val PARALLEL_SIN = 0.07f // ~4°
    private const val MERGE_OFFSET_M = 0.12f
    private const val MERGE_GAP_M = 0.5f
    private const val CORNER_M = 0.4f
    private const val MIN_POINTS_FOR_DEPTH = 150

    /** Mit genug Tiefenpunkten: Linien aus der Punktwolke, sonst die ARCore-Wandebenen. */
    fun build(points: List<Vec2>, planeHints: List<Wall>, nnPoints: List<Vec2> = emptyList()): List<Wall> {
        val all = points + nnPoints
        val raw = if (all.size >= MIN_POINTS_FOR_DEPTH) {
            // KI-Kantenpunkte sind ungenauer als Tiefenpunkte -> etwas größere Toleranz.
            fitLines(all, inlierM = if (nnPoints.isEmpty()) INLIER_M else INLIER_NN_M)
        } else {
            planeHints.filter { length(it) >= 0.8f }
        }
        return refine(raw)
    }

    /** Wände aus der Wanddichte; ohne genug Messungen dienen die ARCore-Wandebenen als Ersatz. */
    fun buildFromEvidence(snapshot: EvidenceSnapshot?, planeHints: List<Wall>): List<Wall> {
        val raw = if (snapshot != null && snapshot.hitCells >= MIN_POINTS_FOR_DEPTH) {
            WallDensityExtractor.extract(snapshot)
        } else {
            planeHints.filter { length(it) >= 0.8f }
        }
        return refine(raw)
    }

    fun refine(walls: List<Wall>): List<Wall> {
        if (walls.isEmpty()) return walls
        val snapped = snapToDominantAxes(walls)
        val merged = mergeCollinear(snapped)
        return closeCorners(merged).filter { length(it) >= 0.5f }
    }

    // ---------- 1. RANSAC ----------

    fun fitLines(points: List<Vec2>, seed: Long = 42, inlierM: Float = INLIER_M): List<Wall> {
        val rnd = Random(seed)
        var rest = points
        val out = ArrayList<Wall>()
        for (line in 0 until MAX_LINES) {
            val n = rest.size
            if (n < MIN_INLIERS) break

            var bestCount = 0
            var bx = 0f; var by = 0f; var bnx = 0f; var bny = 0f
            for (t in 0 until TRIALS) {
                val p = rest[rnd.nextInt(n)]
                val q = rest[rnd.nextInt(n)]
                val d = hypot(q.x - p.x, q.y - p.y)
                if (d < 0.5f || d > 4f) continue
                val nx = -(q.y - p.y) / d
                val ny = (q.x - p.x) / d
                var count = 0
                for (r in rest) {
                    if (abs((r.x - p.x) * nx + (r.y - p.y) * ny) < inlierM) count++
                }
                if (count > bestCount) {
                    bestCount = count; bx = p.x; by = p.y; bnx = nx; bny = ny
                }
            }
            if (bestCount < MIN_INLIERS) break

            // Inlier einsammeln, per Least-Squares verfeinern, noch einmal einsammeln.
            var inMask = BooleanArray(n) { abs((rest[it].x - bx) * bnx + (rest[it].y - by) * bny) < inlierM }
            var inliers = rest.filterIndexed { i, _ -> inMask[i] }
            val (mx, my, ux, uy) = fitLine(inliers)
            val nx = -uy
            val ny = ux
            inMask = BooleanArray(n) { abs((rest[it].x - mx) * nx + (rest[it].y - my) * ny) < inlierM * 1.2f }
            inliers = rest.filterIndexed { i, _ -> inMask[i] }
            if (inliers.size < MIN_INLIERS) break

            out += segmentsAlong(inliers, mx, my, ux, uy)
            rest = rest.filterIndexed { i, _ -> !inMask[i] }
        }
        return out
    }

    private data class Line(val mx: Float, val my: Float, val ux: Float, val uy: Float)

    /** Total-Least-Squares-Gerade durch die Punkte. */
    private fun fitLine(pts: List<Vec2>): Line {
        var mx = 0.0; var my = 0.0
        for (p in pts) { mx += p.x; my += p.y }
        mx /= pts.size; my /= pts.size
        var sxx = 0.0; var syy = 0.0; var sxy = 0.0
        for (p in pts) {
            val dx = p.x - mx; val dy = p.y - my
            sxx += dx * dx; syy += dy * dy; sxy += dx * dy
        }
        val theta = 0.5 * atan2(2 * sxy, sxx - syy)
        return Line(mx.toFloat(), my.toFloat(), cos(theta).toFloat(), sin(theta).toFloat())
    }

    /** Teilt die Inlier entlang der Geraden an Lücken und liefert Strecken ab [MIN_WALL_M]. */
    private fun segmentsAlong(pts: List<Vec2>, mx: Float, my: Float, ux: Float, uy: Float): List<Wall> {
        val ts = pts.map { (it.x - mx) * ux + (it.y - my) * uy }.sorted()
        val result = ArrayList<Wall>()
        var start = ts.first()
        var prev = start
        fun flush(end: Float) {
            if (end - start >= MIN_WALL_M) {
                result += Wall(Vec2(mx + ux * start, my + uy * start), Vec2(mx + ux * end, my + uy * end))
            }
        }
        for (t in ts) {
            if (t - prev > GAP_M) {
                flush(prev)
                start = t
            }
            prev = t
        }
        flush(prev)
        return result
    }

    // ---------- 2. Nachbearbeitung ----------

    /** Wände nahe der Hauptachsen des Gebäudes werden exakt auf diese Achsen gedreht. */
    fun snapToDominantAxes(walls: List<Wall>): List<Wall> {
        val angles = walls.map { atan2((it.b.y - it.a.y).toDouble(), (it.b.x - it.a.x).toDouble()) }
        var s = 0.0
        var c = 0.0
        walls.forEachIndexed { i, w ->
            val len = length(w)
            s += len * sin(4 * angles[i])
            c += len * cos(4 * angles[i])
        }
        val theta0 = atan2(s, c) / 4
        val quarter = PI / 2
        return walls.mapIndexed { i, w ->
            var d = (angles[i] - theta0) % quarter
            if (d >= quarter / 2) d -= quarter
            if (d < -quarter / 2) d += quarter
            if (abs(d) > SNAP_RAD) return@mapIndexed w
            val newAngle = angles[i] - d
            val len = length(w)
            val mx = (w.a.x + w.b.x) / 2
            val my = (w.a.y + w.b.y) / 2
            val dx = (cos(newAngle) * len / 2).toFloat()
            val dy = (sin(newAngle) * len / 2).toFloat()
            Wall(Vec2(mx - dx, my - dy), Vec2(mx + dx, my + dy))
        }
    }

    /** Fasst parallele, deckungsgleiche bzw. fast anschließende Strecken zu einer zusammen. */
    fun mergeCollinear(walls: List<Wall>): List<Wall> {
        val list = walls.toMutableList()
        var changed = true
        while (changed) {
            changed = false
            outer@ for (i in list.indices) {
                for (j in i + 1 until list.size) {
                    val m = tryMerge(list[i], list[j]) ?: continue
                    list[i] = m
                    list.removeAt(j)
                    changed = true
                    break@outer
                }
            }
        }
        return list
    }

    private fun tryMerge(w1: Wall, w2: Wall): Wall? {
        val l1 = length(w1)
        val l2 = length(w2)
        if (l1 < 1e-3f || l2 < 1e-3f) return null
        val ux = (w1.b.x - w1.a.x) / l1
        val uy = (w1.b.y - w1.a.y) / l1
        val vx = (w2.b.x - w2.a.x) / l2
        val vy = (w2.b.y - w2.a.y) / l2
        if (abs(ux * vy - uy * vx) > PARALLEL_SIN) return null
        val nx = -uy
        val ny = ux
        val m1x = (w1.a.x + w1.b.x) / 2
        val m1y = (w1.a.y + w1.b.y) / 2
        val dx = (w2.a.x + w2.b.x) / 2 - m1x
        val dy = (w2.a.y + w2.b.y) / 2 - m1y
        val off = dx * nx + dy * ny
        if (abs(off) > MERGE_OFFSET_M) return null
        val t2 = dx * ux + dy * uy
        val lo1 = -l1 / 2; val hi1 = l1 / 2
        val lo2 = t2 - l2 / 2; val hi2 = t2 + l2 / 2
        if (max(lo2 - hi1, lo1 - hi2) > MERGE_GAP_M) return null
        val lo = min(lo1, lo2)
        val hi = max(hi1, hi2)
        val shift = off * l2 / (l1 + l2)
        val bx = m1x + nx * shift
        val by = m1y + ny * shift
        return Wall(Vec2(bx + ux * lo, by + uy * lo), Vec2(bx + ux * hi, by + uy * hi))
    }

    /** Verlängert/kürzt Wandenden bis zum Schnittpunkt mit einer nahen, nicht parallelen Wand. */
    fun closeCorners(walls: List<Wall>): List<Wall> {
        return walls.mapIndexed { i, w ->
            Wall(
                moveToCorner(w.a, w, walls, i),
                moveToCorner(w.b, w, walls, i),
            )
        }
    }

    private fun moveToCorner(end: Vec2, own: Wall, walls: List<Wall>, selfIndex: Int): Vec2 {
        val lo = length(own)
        if (lo < 1e-3f) return end
        val ux = (own.b.x - own.a.x) / lo
        val uy = (own.b.y - own.a.y) / lo
        var best = end
        var bestDist = CORNER_M
        for (j in walls.indices) {
            if (j == selfIndex) continue
            val o = walls[j]
            val lj = length(o)
            if (lj < 1e-3f) continue
            val vx = (o.b.x - o.a.x) / lj
            val vy = (o.b.y - o.a.y) / lj
            val cross = ux * vy - uy * vx
            if (abs(cross) < 0.5f) continue // fast parallel
            // Schnitt: own.a + t*u == o.a + s*v
            val qx = o.a.x - own.a.x
            val qy = o.a.y - own.a.y
            val t = (qx * vy - qy * vx) / cross
            val s = (qx * uy - qy * ux) / cross
            if (s < -CORNER_M || s > lj + CORNER_M) continue
            val px = own.a.x + ux * t
            val py = own.a.y + uy * t
            val d = hypot(px - end.x, py - end.y)
            if (d < bestDist) {
                bestDist = d
                best = Vec2(px, py)
            }
        }
        return best
    }

    fun length(w: Wall): Float = hypot(w.b.x - w.a.x, w.b.y - w.a.y)
}
