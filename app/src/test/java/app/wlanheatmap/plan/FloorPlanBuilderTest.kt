package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FloorPlanBuilderTest {

    private fun rectanglePoints(w: Float, h: Float, rotDeg: Double, noise: Double): List<Vec2> {
        val rnd = Random(1)
        val rot = rotDeg * PI / 180
        val corners = listOf(0f to 0f, w to 0f, w to h, 0f to h)
        val pts = ArrayList<Vec2>()
        for (i in corners.indices) {
            val (ax, ay) = corners[i]
            val (bx, by) = corners[(i + 1) % 4]
            val len = hypot(bx - ax, by - ay)
            var t = 0f
            while (t <= len) {
                val x = ax + (bx - ax) * t / len + (rnd.nextGaussian() * noise).toFloat()
                val y = ay + (by - ay) * t / len + (rnd.nextGaussian() * noise).toFloat()
                pts += Vec2(
                    (x * cos(rot) - y * sin(rot)).toFloat(),
                    (x * sin(rot) + y * cos(rot)).toFloat(),
                )
                t += 0.05f
            }
        }
        return pts
    }

    @Test
    fun rectangleBecomesFourSquareWalls() {
        val walls = FloorPlanBuilder.build(rectanglePoints(4f, 3f, 20.0, 0.01), emptyList())
        assertEquals(4, walls.size)
        val total = walls.sumOf { FloorPlanBuilder.length(it).toDouble() }
        assertTrue("Gesamtlänge $total", total in 13.0..15.0)

        val first = walls[0]
        val l0 = FloorPlanBuilder.length(first)
        val ux = (first.b.x - first.a.x) / l0
        val uy = (first.b.y - first.a.y) / l0
        for (w in walls) {
            val l = FloorPlanBuilder.length(w)
            val vx = (w.b.x - w.a.x) / l
            val vy = (w.b.y - w.a.y) / l
            val parallel = abs(ux * vy - uy * vx) < 0.02f
            val perpendicular = abs(ux * vx + uy * vy) < 0.02f
            assertTrue("Wand nicht achsparallel", parallel || perpendicular)
        }
    }

    @Test
    fun overlappingCollinearWallsAreMerged() {
        val merged = FloorPlanBuilder.mergeCollinear(
            listOf(
                Wall(Vec2(0f, 0f), Vec2(2f, 0f)),
                Wall(Vec2(1.5f, 0.05f), Vec2(4f, 0.05f)),
            ),
        )
        assertEquals(1, merged.size)
        assertEquals(4f, FloorPlanBuilder.length(merged[0]), 0.05f)
    }

    @Test
    fun almostPerpendicularWallsAreSnapped() {
        val a = 92.0 * PI / 180
        val snapped = FloorPlanBuilder.snapToDominantAxes(
            listOf(
                Wall(Vec2(0f, 0f), Vec2(3f, 0f)),
                Wall(Vec2(0f, 0f), Vec2((3 * cos(a)).toFloat(), (3 * sin(a)).toFloat())),
            ),
        )
        val u = snapped[0]
        val v = snapped[1]
        val dot = (u.b.x - u.a.x) * (v.b.x - v.a.x) + (u.b.y - u.a.y) * (v.b.y - v.a.y)
        assertEquals(0f, dot, 0.01f)
    }

    @Test
    fun nearbyEndsAreJoinedToCorner() {
        val closed = FloorPlanBuilder.closeCorners(
            listOf(
                Wall(Vec2(0f, 0f), Vec2(3.9f, 0f)),
                Wall(Vec2(4f, 0.1f), Vec2(4f, 3f)),
            ),
        )
        assertEquals(4f, closed[0].b.x, 0.01f)
        assertEquals(0f, closed[1].a.y, 0.01f)
    }
}
