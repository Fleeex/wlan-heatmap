package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Macht aus manuell gesetzten Ecken einen sauberen Raum:
 *  - Reihenfolge reparieren, falls sich die Kanten kreuzen (Abschnitte umdrehen, auch für verwinkelte Räume)
 *  - doppelte und fast auf einer Geraden liegende Ecken entfernen
 *  - fast rechtwinklige (±7°) bzw. fast diagonale (±5°) Kanten ausrichten, schräge Wände unverändert lassen; Ecken als Schnittpunkte
 *    benachbarter Kanten neu berechnen – so bleibt der Raum geschlossen und rechtwinklig
 */
object RoomPolygon {
    private const val DUPLICATE_M = 0.2f
    private const val COLLINEAR_DEG = 6.0
    private const val MAX_SHIFT_M = 1.0f

    fun fromCorners(input: List<Vec2>): List<Wall> {
        var c = dedupe(input)
        if (c.size < 2) return emptyList()
        if (c.size == 2) return FloorPlanBuilder.refine(listOf(Wall(c[0], c[1])))

        if (selfIntersects(c)) c = untangle(c)
        c = dropCollinear(c)
        if (c.size < 3) return FloorPlanBuilder.refine(listOf(Wall(c.first(), c.last())))

        val n = c.size
        val angles = DoubleArray(n) { atan2((c[(it + 1) % n].y - c[it].y).toDouble(), (c[(it + 1) % n].x - c[it].x).toDouble()) }
        val theta0 = AngleSnap.dominant(angles, DoubleArray(n) { dist(c[it], c[(it + 1) % n]).toDouble() })

        // Jede Kante als Gerade: Punkt (Kantenmitte) + Richtung
        val px = FloatArray(n)
        val py = FloatArray(n)
        val dx = FloatArray(n)
        val dy = FloatArray(n)
        for (i in 0 until n) {
            val a = AngleSnap.snap(angles[i], theta0)
            val b = c[(i + 1) % n]
            px[i] = (c[i].x + b.x) / 2
            py[i] = (c[i].y + b.y) / 2
            dx[i] = cos(a).toFloat()
            dy[i] = sin(a).toFloat()
        }

        // Neue Ecke i = Schnitt der Kanten i-1 und i
        val v = List(n) { i ->
            val p = (i - 1 + n) % n
            val cross = dx[p] * dy[i] - dy[p] * dx[i]
            if (abs(cross) < 0.3f) {
                c[i]
            } else {
                val qx = px[i] - px[p]
                val qy = py[i] - py[p]
                val t = (qx * dy[i] - qy * dx[i]) / cross
                val hit = Vec2(px[p] + dx[p] * t, py[p] + dy[p] * t)
                if (dist(hit, c[i]) > MAX_SHIFT_M) c[i] else hit
            }
        }
        val result = if (selfIntersects(v)) c else v
        return List(result.size) { Wall(result[it], result[(it + 1) % result.size]) }
            .filter { dist(it.a, it.b) >= 0.1f }
    }

    fun selfIntersects(p: List<Vec2>): Boolean {
        val n = p.size
        if (n < 4) return false
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                if (j == i + 1 || (i == 0 && j == n - 1)) continue // Nachbarkanten
                if (segmentsCross(p[i], p[(i + 1) % n], p[j], p[(j + 1) % n])) return true
            }
        }
        return false
    }

    private fun segmentsCross(a: Vec2, b: Vec2, c: Vec2, d: Vec2): Boolean {
        fun orient(p: Vec2, q: Vec2, r: Vec2) = (q.x - p.x) * (r.y - p.y) - (q.y - p.y) * (r.x - p.x)
        val o1 = orient(a, b, c)
        val o2 = orient(a, b, d)
        val o3 = orient(c, d, a)
        val o4 = orient(c, d, b)
        return (o1 > 0) != (o2 > 0) && (o3 > 0) != (o4 > 0)
    }

    /**
     * Kreuzungen auflösen, indem der Abschnitt zwischen zwei sich kreuzenden Kanten umgedreht wird.
     * Funktioniert auch für L-, U- und andere verwinkelte Räume und behält die Reihenfolge sonst bei.
     */
    private fun untangle(p: List<Vec2>): List<Vec2> {
        val c = p.toMutableList()
        val n = c.size
        repeat(n * n) {
            var found = false
            loop@ for (i in 0 until n) {
                for (j in i + 2 until n) {
                    if (i == 0 && j == n - 1) continue
                    if (segmentsCross(c[i], c[i + 1], c[j], c[(j + 1) % n])) {
                        c.subList(i + 1, j + 1).reverse()
                        found = true
                        break@loop
                    }
                }
            }
            if (!found) return c
        }
        return if (selfIntersects(c)) sortAroundCentroid(p) else c
    }

    private fun sortAroundCentroid(p: List<Vec2>): List<Vec2> {
        val cx = p.map { it.x }.average()
        val cy = p.map { it.y }.average()
        return p.sortedBy { atan2(it.y - cy, it.x - cx) }
    }

    private fun dedupe(p: List<Vec2>): List<Vec2> {
        val out = ArrayList<Vec2>()
        for (q in p) if (out.isEmpty() || dist(out.last(), q) >= DUPLICATE_M) out += q
        while (out.size > 2 && dist(out.first(), out.last()) < DUPLICATE_M) out.removeAt(out.size - 1)
        return out
    }

    private fun dropCollinear(p: List<Vec2>): List<Vec2> {
        val out = p.toMutableList()
        var changed = true
        while (changed && out.size > 3) {
            changed = false
            for (i in out.indices) {
                val a = out[(i - 1 + out.size) % out.size]
                val b = out[i]
                val c = out[(i + 1) % out.size]
                val a1 = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
                val a2 = atan2((c.y - b.y).toDouble(), (c.x - b.x).toDouble())
                var diff = abs(a2 - a1) % (2 * PI)
                if (diff > PI) diff = 2 * PI - diff
                if (Math.toDegrees(diff) < COLLINEAR_DEG) {
                    out.removeAt(i)
                    changed = true
                    break
                }
            }
        }
        return out
    }

    private fun dist(a: Vec2, b: Vec2) = hypot(a.x - b.x, a.y - b.y)
}
