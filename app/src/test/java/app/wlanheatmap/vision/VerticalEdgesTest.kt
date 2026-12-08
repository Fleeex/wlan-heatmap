package app.wlanheatmap.vision

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.plan.EdgeEvidence
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerticalEdgesTest {
    /** Kamera an (x, 1.3, z), waagerecht in Richtung yaw (0 = Blick in −Z). Spaltenweise Kamera→Welt. */
    private fun pose(x: Float, z: Float, yaw: Float): FloatArray {
        val c = cos(yaw)
        val s = sin(yaw)
        // Kamera-X (rechts), Kamera-Y (oben), Kamera-Z (nach hinten) in Weltkoordinaten
        return floatArrayOf(
            c, 0f, -s, 0f,
            0f, 1f, 0f, 0f,
            s, 0f, c, 0f,
            x, 1.3f, z, 1f,
        )
    }

    @Test
    fun stepEdgeIsFoundAtItsColumn() {
        val w = 320
        val h = 240
        val px = ByteArray(w * h) { i -> if (i % w < 150) 60 else 180.toByte() }
        val view = PinholeView(250f, 250f, 160f, 120f, pose(0f, 0f, 0f))
        val edges = VerticalEdges.detect(GrayImage(w, h, px), view)
        assertEquals(1, edges.size)
        assertEquals(150f, edges[0].u, 1.5f)
        assertTrue(edges[0].support > 0.8f)
    }

    @Test
    fun steepViewDownIsIgnored() {
        // Kamera blickt senkrecht nach unten: Welt-Oben zeigt aus dem Bild heraus
        val m = floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 1f, 0f, 0f, 0f, 1.3f, 0f, 1f)
        val img = GrayImage(64, 48, ByteArray(64 * 48) { i -> if (i % 64 < 30) 0 else 200.toByte() })
        assertTrue(VerticalEdges.detect(img, PinholeView(50f, 50f, 32f, 24f, m)).isEmpty())
    }

    @Test
    fun bearingsFromSeveralPlacesTriangulateTheCorner() {
        val ev = EdgeEvidence()
        val corner = Vec2(3f, -2f)
        val spots = listOf(Vec2(0f, 0f), Vec2(1f, 1f), Vec2(2.5f, 1.5f), Vec2(-0.5f, -1.5f))
        for (s in spots) repeat(3) { ev.addBearing(s.x, s.y, corner.x - s.x, corner.y - s.y, 1f) }
        // Einzelne Kante, nur aus einer Richtung gesehen – darf keine Ecke ergeben
        repeat(6) { ev.addBearing(0f, 0f, -1f, 0.2f, 1f) }
        val peaks = ev.peaks()
        assertTrue("keine Spitze", peaks.isNotEmpty())
        val best = peaks.first()
        assertTrue("Spitze ${best.pos}", hypot(best.pos.x - corner.x, best.pos.y - corner.y) < 0.12f)
        assertTrue(peaks.none { it.pos.x < -0.5f })
        assertTrue(EdgeEvidence.attraction(Vec2(3.05f, -2f), peaks) > 0.3f)
        assertTrue(EdgeEvidence.attraction(Vec2(4f, -2f), peaks) == 0f)
    }

    @Test
    fun projectionAndRayAreInverse() {
        val view = PinholeView(250f, 250f, 160f, 120f, pose(1f, 2f, 0.7f))
        val dir = FloatArray(3)
        view.rayDir(200f, 90f, dir)
        val p = floatArrayOf(view.camX + 3 * dir[0], view.camY + 3 * dir[1], view.camZ + 3 * dir[2])
        val uv = FloatArray(2)
        assertTrue(view.project(p[0], p[1], p[2], uv))
        assertEquals(200f, uv[0], 0.01f)
        assertEquals(90f, uv[1], 0.01f)
        assertTrue(atan2(dir[2], dir[0]).isFinite())
    }
}
