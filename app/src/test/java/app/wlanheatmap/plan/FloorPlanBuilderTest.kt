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
