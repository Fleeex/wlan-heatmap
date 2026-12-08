package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomSnapperTest {
    /** Wandpunkte eines echten Raums 4 × 3 m (0..4, 0..3) als Dichtekarte. */
    private fun scannedRoom(): DensityMap {
        val ev = WallEvidence()
        val corners = listOf(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f))
        repeat(6) {
            val pts = ArrayList<Float>()
            for (i in 0 until 4) {
                val a = corners[i]
                val b = corners[(i + 1) % 4]
                val len = hypot(b.x - a.x, b.y - a.y)
                var t = 0f
                while (t < len) {
                    pts += a.x + (b.x - a.x) * t / len
                    pts += a.y + (b.y - a.y) * t / len
                    t += 0.02f
                }
            }
            val arr = pts.toFloatArray()
            ev.addPoints(arr, arr.size / 2, 2f, 1.5f, 1f, 0.3f)
        }
        return WallDensityExtractor.densityMap(ev.snapshot()!!)!!
    }

    private fun room(vararg c: Vec2) = List(c.size) { Wall(c[it], c[(it + 1) % c.size]) }

    @Test
    fun offsetCornersMoveOntoScannedWalls() {
        // Ecken ~15–20 cm daneben gesetzt
        val manual = room(Vec2(0.15f, -0.2f), Vec2(4.2f, -0.2f), Vec2(4.2f, 2.85f), Vec2(0.15f, 2.85f))
        val snapped = RoomSnapper.snap(manual, scannedRoom())
        val expected = listOf(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f))
        snapped.forEachIndexed { i, w ->
            assertEquals("Ecke $i x", expected[i].x, w.a.x, 0.06f)
            assertEquals("Ecke $i y", expected[i].y, w.a.y, 0.06f)
        }
    }

    @Test
    fun withoutScanEvidenceCornersStay() {
        val manual = room(Vec2(10f, 10f), Vec2(13f, 10f), Vec2(13f, 12f), Vec2(10f, 12f))
        assertEquals(manual, RoomSnapper.snap(manual, scannedRoom()))
    }

    @Test
    fun duplicateAutoWallsAreHidden() {
        val manual = room(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f))
        val auto = listOf(Wall(Vec2(0.5f, 0.1f), Vec2(3.5f, 0.1f)), Wall(Vec2(6f, 0f), Vec2(6f, 3f)))
        val left = RoomSnapper.withoutDuplicates(auto, manual)
        assertEquals(1, left.size)
        assertTrue(left[0].a.x == 6f)
    }
}
