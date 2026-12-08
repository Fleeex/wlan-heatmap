package app.wlanheatmap.plan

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
    private const val SNAP_M = 0.5f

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
                }
                o += step
            }
            if (open >= MIN_VOTES && open >= MIN_SHARE * all) marks += t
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
