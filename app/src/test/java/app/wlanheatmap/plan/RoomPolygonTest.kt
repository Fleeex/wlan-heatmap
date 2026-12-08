package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomPolygonTest {
    private fun area(walls: List<Wall>) = abs(walls.sumOf { (it.a.x * it.b.y - it.b.x * it.a.y).toDouble() }) / 2

    private fun assertOrthogonal(walls: List<Wall>) {
        val first = walls[0]
        val ux = first.b.x - first.a.x
        val uy = first.b.y - first.a.y
        for (w in walls) {
            val vx = w.b.x - w.a.x
            val vy = w.b.y - w.a.y
            val l = Math.hypot(vx.toDouble(), vy.toDouble()) * Math.hypot(ux.toDouble(), uy.toDouble())
            val cos = abs(ux * vx + uy * vy) / l
            val sin = abs(ux * vy - uy * vx) / l
            assert(cos < 0.02 || sin < 0.02) { "Wand nicht rechtwinklig: $w" }
        }
    }

    @Test
    fun crossedCornerOrderIsRepaired() {
        // Ecken in "Schleifen"-Reihenfolge -> Kanten kreuzen sich
        val walls = RoomPolygon.fromCorners(
            listOf(Vec2(0f, 0f), Vec2(4.1f, 3f), Vec2(4f, -0.1f), Vec2(0.1f, 3.05f)),
        )
        assertEquals(4, walls.size)
        assertFalse(RoomPolygon.selfIntersects(walls.map { it.a }))
        assertOrthogonal(walls)
        assertEquals(12.0, area(walls), 0.8)
    }

    @Test
    fun noisyLShapeBecomesClosedRightAngledRoom() {
        val walls = RoomPolygon.fromCorners(
            listOf(
                Vec2(0f, 0f), Vec2(5.05f, 0.1f), Vec2(5f, 2.05f),
                Vec2(2.1f, 1.95f), Vec2(2f, 4.1f), Vec2(-0.05f, 4f),
            ),
        )
        assertEquals(6, walls.size)
        assertOrthogonal(walls)
        // geschlossen: Ende jeder Wand = Anfang der nächsten
        for (i in walls.indices) {
            val next = walls[(i + 1) % walls.size]
            assertEquals(walls[i].b.x, next.a.x, 1e-4f)
            assertEquals(walls[i].b.y, next.a.y, 1e-4f)
        }
        assertEquals(5.0 * 2 + 2.0 * 2, area(walls), 0.8)
    }

    @Test
    fun collinearAndDuplicateCornersAreDropped() {
        val walls = RoomPolygon.fromCorners(
            listOf(Vec2(0f, 0f), Vec2(2f, 0.02f), Vec2(4f, 0f), Vec2(4.05f, 0f), Vec2(4f, 3f), Vec2(0f, 3f)),
        )
        assertEquals(4, walls.size)
    }

    private fun angleDeg(w: Wall) = Math.toDegrees(kotlin.math.atan2((w.b.y - w.a.y).toDouble(), (w.b.x - w.a.x).toDouble()))

    @Test
    fun chamferedCornerKeepsItsDiagonal() {
        // 5 × 4 m mit abgeschrägter Ecke (45°), leicht verrauscht
        val walls = RoomPolygon.fromCorners(
            listOf(Vec2(0f, 0f), Vec2(5.03f, 0.02f), Vec2(5f, 3.02f), Vec2(4.02f, 4f), Vec2(0.02f, 3.98f)),
        )
        assertEquals(5, walls.size)
        val diag = walls.first { it.a.y > 2.5f && it.b.y > 2.5f && it.a.x > 3.5f && it.b.x > 3.5f }
        assertEquals(135.0, angleDeg(diag), 0.5)
        assertEquals(20.0 - 0.5, area(walls), 0.6)
    }

    @Test
    fun genuinelySlantedWallIsNotForcedSquare() {
        // Trapez: rechte Wand steht 15° schräg
        val walls = RoomPolygon.fromCorners(
            listOf(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4.8f, 3f), Vec2(0f, 3f)),
        )
        assertEquals(4, walls.size)
        val slanted = walls.first { it.a.x > 3.5f && it.b.x > 3.5f }
        val deg = abs(angleDeg(slanted))
        assertTrue("Winkel $deg", abs(deg - 75.07) < 1.0 || abs(deg - 104.93) < 1.0)
    }

    @Test
    fun swappedCornersInLShapeAreUntangled() {
        // L-Form, zwei Ecken vertauscht gesetzt -> Kanten kreuzen sich
        val walls = RoomPolygon.fromCorners(
            listOf(Vec2(0f, 0f), Vec2(5f, 2f), Vec2(5f, 0f), Vec2(2f, 2f), Vec2(2f, 4f), Vec2(0f, 4f)),
        )
        assertFalse(RoomPolygon.selfIntersects(walls.map { it.a }))
        assertEquals(6, walls.size)
        assertEquals(14.0, area(walls), 0.5)
    }
}
