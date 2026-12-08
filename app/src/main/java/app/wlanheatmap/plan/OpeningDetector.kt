package app.wlanheatmap.plan

import app.wlanheatmap.model.CornerRay
import app.wlanheatmap.model.Opening
import app.wlanheatmap.model.OpeningType
import app.wlanheatmap.model.PlanMath
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import app.wlanheatmap.project.ProjectStore

/**
 * Türen und Fenster:
 *  - automatisch: Entlang jeder Wand wird gezählt, wie viele Tiefenpunkte die KI als Tür bzw. Fenster
 *    eingestuft hat. Zusammenhängende Abschnitte mit passender Breite werden zur Öffnung.
 *  - manuell: zwei angepeilte Punkte werden auf die nächste Wand gelegt.
 */
object OpeningDetector {
    private const val BAND_M = 0.15f
    private const val TRIM_M = 0.05f
    private const val GAP_M = 0.15f
    private const val MIN_VOTES = 2f
    private const val MIN_SHARE = 0.25f
    private const val DOOR_SHARE = 0.4f
    private const val SNAP_M = 0.5f
    private const val MAX_WIDTH_M = 4f
    private const val ON_WALL_M = 0.25f

    private val DOOR_WIDTH = 0.55f..2.2f
    private val WINDOW_WIDTH = 0.35f..3.5f

    fun detect(walls: List<Wall>, s: EvidenceSnapshot?): List<Opening> {
        if (s == null) return emptyList()
        val out = ArrayList<Opening>()
        for (w in walls) {
            out += runs(w, s, OpeningType.DOOR)
            out += runs(w, s, OpeningType.WINDOW)
        }
        return out
    }

    private fun runs(w: Wall, s: EvidenceSnapshot, type: OpeningType): List<Opening> {
        val len = PlanMath.length(w)
        if (len < 0.5f) return emptyList()
        val ux = (w.b.x - w.a.x) / len
        val uz = (w.b.y - w.a.y) / len
        val src = if (type == OpeningType.DOOR) s.door else s.window
        val step = s.cellM
        val marks = ArrayList<Float>()
        var t = TRIM_M
        while (t <= len - TRIM_M) {
            var open = 0f
            var all = 0f
            var sem = 0f
            var o = -BAND_M
            while (o <= BAND_M) {
                val x = w.a.x + ux * t - uz * o
                val z = w.a.y + uz * t + ux * o
                val i = ((x - s.originX) / s.cellM).toInt()
                val j = ((z - s.originZ) / s.cellM).toInt()
                if (i in 0 until s.w && j in 0 until s.h) {
                    val k = j * s.w + i
                    open += src[k]
                    all += s.hits[k]
                    sem += s.wallSem[k]
                }
                o += step
            }
            // Tür: Anteil „Tür“ unter allen KI-Einstufungen an dieser Wandstelle (über die Zeit gesammelt).
            // Fenster: durchs Glas gehende Strahlen gegenüber den Wandtreffern.
            val ok = if (type == OpeningType.DOOR && sem > 0f) {
                open >= MIN_VOTES && open >= DOOR_SHARE * (open + sem)
            } else {
                open >= MIN_VOTES && open >= MIN_SHARE * all
            }
            if (ok) marks += t
            t += step
        }
        val range = if (type == OpeningType.DOOR) DOOR_WIDTH else WINDOW_WIDTH
        val out = ArrayList<Opening>()
        var start = 0
        while (start < marks.size) {
            var end = start
            while (end + 1 < marks.size && marks[end + 1] - marks[end] <= GAP_M) end++
            val t0 = marks[start] - step / 2
            val t1 = marks[end] + step / 2
            if (t1 - t0 in range) {
                out += Opening(
                    id = "auto-" + ProjectStore.newId(),
                    type = type,
                    a = Vec2(w.a.x + ux * t0, w.a.y + uz * t0),
                    b = Vec2(w.a.x + ux * t1, w.a.y + uz * t1),
                    auto = true,
                )
            }
            start = end + 1
        }
        return out
    }

    /**
     * Punkt, an dem der Blickstrahl (von oben gesehen) die nächste Wand trifft. So kann man eine
     * Öffnung direkt anpeilen, in jeder Höhe – der frühere Schnitt mit dem Boden landete bei Fenstern
     * meterweit hinter der Wand.
     */
    fun hitWall(ray: CornerRay, walls: List<Wall>): Vec2? {
        val len = kotlin.math.hypot(ray.dx, ray.dz)
        if (len < 0.05f) return null
        val ux = ray.dx / len
        val uz = ray.dz / len
        var best: Vec2? = null
        var bestT = Float.MAX_VALUE
        for (w in walls) {
            val ex = w.b.x - w.a.x
            val ez = w.b.y - w.a.y
            val cross = ux * ez - uz * ex
            if (kotlin.math.abs(cross) < 1e-4f) continue
            val qx = w.a.x - ray.ox
            val qz = w.a.y - ray.oz
            val t = (qx * ez - qz * ex) / cross
            val s = (qx * uz - qz * ux) / cross
            if (t > 0.3f && t < bestT && s >= -0.05f && s <= 1.05f) {
                bestT = t
                best = Vec2(ray.ox + ux * t, ray.oz + uz * t)
            }
        }
        return best
    }

    /** Öffnung liegt auf einer Wand und hat eine realistische Breite. */
    fun isPlausible(o: Opening, walls: List<Wall>): Boolean {
        if (o.widthM !in 0.3f..MAX_WIDTH_M) return false
        val mid = Vec2((o.a.x + o.b.x) / 2, (o.a.y + o.b.y) / 2)
        return walls.any { PlanMath.distToSegment(mid, it) <= ON_WALL_M }
    }

    /** Automatische Öffnungen an Stellen, an denen der Nutzer eine gelöscht hat, nicht wieder anzeigen. */
    fun withoutSuppressed(openings: List<Opening>, suppressed: List<Vec2>): List<Opening> =
        if (suppressed.isEmpty()) openings else openings.filterNot { o ->
            if (!o.auto) return@filterNot false
            val mid = Vec2((o.a.x + o.b.x) / 2, (o.a.y + o.b.y) / 2)
            suppressed.any { kotlin.math.hypot(it.x - mid.x, it.y - mid.y) < 0.4f }
        }

    /** Legt eine von Hand gesetzte Öffnung auf die nächste Wand (falls eine nah genug ist). */
    fun snapToWall(a: Vec2, b: Vec2, walls: List<Wall>): Pair<Vec2, Vec2> {
        val best = walls.minByOrNull { maxOf(PlanMath.distToSegment(a, it), PlanMath.distToSegment(b, it)) }
            ?: return a to b
        if (maxOf(PlanMath.distToSegment(a, best), PlanMath.distToSegment(b, best)) > SNAP_M) return a to b
        return PlanMath.projectOnto(a, best) to PlanMath.projectOnto(b, best)
    }

    /** Automatische Öffnungen, die eine manuelle überlappen, werden verworfen. */
    fun merge(manual: List<Opening>, auto: List<Opening>): List<Opening> =
        manual + auto.filter { o ->
            val mid = Vec2((o.a.x + o.b.x) / 2, (o.a.y + o.b.y) / 2)
            manual.none { PlanMath.distToSegment(mid, Wall(it.a, it.b)) < 0.3f }
        }
}
