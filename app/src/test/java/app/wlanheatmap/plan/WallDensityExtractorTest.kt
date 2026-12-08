package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WallDensityExtractorTest {
    private val rot = 20.0 * PI / 180

    private fun rotate(x: Double, y: Double) =
        Vec2((x * cos(rot) - y * sin(rot)).toFloat(), (x * sin(rot) + y * cos(rot)).toFloat())

    /** Rechteck 4 × 3 m um den Ursprung, um 20° gedreht. */
    private val corners = listOf(rotate(-2.0, -1.5), rotate(2.0, -1.5), rotate(2.0, 1.5), rotate(-2.0, 1.5))

    private fun distanceToSegment(p: Vec2, a: Vec2, b: Vec2): Float {
        val abx = b.x - a.x
        val aby = b.y - a.y
        val t = (((p.x - a.x) * abx + (p.y - a.y) * aby) / (abx * abx + aby * aby)).coerceIn(0f, 1f)
        return hypot(p.x - (a.x + t * abx), p.y - (a.y + t * aby))
    }

    private fun distanceToRoom(p: Vec2) = (0 until 4).minOf { distanceToSegment(p, corners[it], corners[(it + 1) % 4]) }

    private fun scanRoom(ev: WallEvidence, passes: Int, noise: Double, ghosts: Boolean = false) {
        val rnd = Random(7)
        repeat(passes) {
            val pts = ArrayList<Float>()
            for (i in 0 until 4) {
                val a = corners[i]
                val b = corners[(i + 1) % 4]
                val len = hypot(b.x - a.x, b.y - a.y)
                var t = 0f
                while (t < len) {
                    pts += a.x + (b.x - a.x) * t / len + (rnd.nextGaussian() * noise).toFloat()
                    pts += a.y + (b.y - a.y) * t / len + (rnd.nextGaussian() * noise).toFloat()
                    t += 0.02f
                }
            }
            val arr = pts.toFloatArray()
            ev.addPoints(arr, arr.size / 2, 0f, 0f, hitWeight = 1f, freeWeight = 0.3f)
        }
        if (ghosts) {
            // Ein einmal gemessener "Geist" mitten im Raum (z. B. vorbeilaufende Person), später oft durchstrahlt
            ev.addPoints(floatArrayOf(0.8f, 0.4f), 1, 0f, 0f, hitWeight = 1f, freeWeight = 0f)
        }
    }

    @Test
    fun rectangleGivesFourWallsOnTheTrueEdges() {
        val ev = WallEvidence()
        scanRoom(ev, passes = 8, noise = 0.015)
        val walls = FloorPlanBuilder.refine(WallDensityExtractor.extract(ev.snapshot()!!))
        assertEquals("Wände: $walls", 4, walls.size)
        for (w in walls) {
            val mid = Vec2((w.a.x + w.b.x) / 2, (w.a.y + w.b.y) / 2)
            assertTrue("Wand ${distanceToRoom(mid)} m neben der Sollkante", distanceToRoom(mid) < 0.08f)
        }
        val total = walls.sumOf { FloorPlanBuilder.length(it).toDouble() }
        assertTrue("Gesamtlänge $total", total in 12.5..15.5)
    }

    @Test
    fun noisyShortScanStillFindsWalls() {
        val ev = WallEvidence()
        scanRoom(ev, passes = 3, noise = 0.03, ghosts = true)
        val walls = WallDensityExtractor.extract(ev.snapshot()!!)
        assertTrue("nur ${walls.size} Wände", walls.size >= 4)
        // Nichts mitten im Raum: jede erkannte Wand liegt an der Raumkante
        for (w in walls) {
            val mid = Vec2((w.a.x + w.b.x) / 2, (w.a.y + w.b.y) / 2)
            assertTrue(distanceToRoom(mid) < 0.12f)
        }
    }

    @Test
    fun freeSpaceCancelsContradictedHits() {
        val ev = WallEvidence()
        // Ein Treffer bei (1, 0), danach gehen viele Strahlen ungehindert dahinter hindurch (Treffer bei (4, 0)).
        ev.addPoints(floatArrayOf(1f, 0f), 1, 0f, 0f, hitWeight = 1f, freeWeight = 0f)
        val far = FloatArray(2 * 40) { if (it % 2 == 0) 4f else 0f }
        ev.addPoints(far, 40, 0f, 0f, hitWeight = 0f, freeWeight = 0.5f)
        val s = ev.snapshot()!!
        val i = ((1f - s.originX) / s.cellM).toInt()
        val j = ((0f - s.originZ) / s.cellM).toInt()
        var hits = 0f
        var free = 0f
        for (dj in -1..1) for (di in -1..1) { // Nachbarzellen mitnehmen, falls die Rundung eine Zelle verschiebt
            hits += s.hits[(j + dj) * s.w + (i + di)]
            free += s.free[(j + dj) * s.w + (i + di)]
        }
        assertTrue("Treffer $hits sollte durch freien Raum $free entkräftet sein", free * 0.5f > hits)
    }

    @Test
    fun snapshotCoversOnlyTouchedArea() {
        val ev = WallEvidence()
        ev.addPoints(floatArrayOf(1f, 1f, 2f, 2f), 2, 0f, 0f, 1f, 0f)
        val s = ev.snapshot()!!
        assertTrue(s.w < 100 && s.h < 100)
        assertEquals(2, s.hitCells)
        assertTrue(max(s.w, s.h) >= min(s.w, s.h))
    }
}
