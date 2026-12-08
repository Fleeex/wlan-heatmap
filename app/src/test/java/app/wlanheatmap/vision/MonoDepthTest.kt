package app.wlanheatmap.vision

import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonoDepthTest {
    @Test
    fun scaleFitRecoversAffineInverseDepthDespiteOutliers() {
        val rnd = Random(3)
        val n = 200
        val pred = FloatArray(n)
        val inv = FloatArray(n)
        for (i in 0 until n) {
            val d = 0.8f + 3.5f * rnd.nextFloat()
            pred[i] = ((1f / d) - 0.1f) / 2f + (rnd.nextGaussian() * 0.003).toFloat()
            inv[i] = 1f / d
        }
        for (i in 0 until 25) inv[i] = 1f / (0.4f + rnd.nextFloat()) // falsche ARCore-Werte
        val fit = ScaleFit.fit(pred, inv, n)
        assertNotNull(fit)
        assertEquals(2f, fit!!.a, 0.1f)
        assertEquals(0.1f, fit.b, 0.02f)
        assertTrue(fit.inliers >= 160)
        assertTrue(fit.relError < 0.05f)
    }

    @Test
    fun scaleFitRejectsTooFewOrContradictingPoints() {
        assertNull(ScaleFit.fit(FloatArray(10) { it.toFloat() }, FloatArray(10) { 1f }, 10))
        val pred = FloatArray(50) { it / 50f }
        val inv = FloatArray(50) { 1f - it / 60f } // näher = kleiner -> widersprüchlich
        assertNull(ScaleFit.fit(pred, inv, 50))
    }

    @Test
    fun wallInMonoDepthBecomesWallPointsFloorDoesNot() {
        // Kamera auf 1,3 m, Blick waagerecht in −Z; Wand bei z = −3, darunter Boden (y = 0)
        val gw = 84
        val gh = 63
        val m = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1.3f, 0f, 1f)
        val view = PinholeView(70f, 70f, gw / 2f, gh / 2f, m)
        val fit = ScaleFit.Fit(1f, 0f, 100, 0.02f) // pred = 1/d
        val pred = FloatArray(gw * gh)
        val dir = FloatArray(3)
        for (v in 0 until gh) for (u in 0 until gw) {
            view.rayDir(u + 0.5f, v + 0.5f, dir)
            val tWall = (-3f) / dir[2]
            val tFloor = if (dir[1] < 0) -1.3f / dir[1] else Float.MAX_VALUE
            val t = minOf(tWall, tFloor)
            val axial = t * -dir[2] // Tiefe entlang der optischen Achse
            pred[v * gw + u] = 1f / axial
        }
        val pts = MonoDepthGeometry.points(pred, gw, gh, fit, view, floorY = 0f, ceilingY = 2.5f)
        assertTrue("Punkte: ${pts.n}", pts.n > 30)
        for (i in 0 until pts.n) {
            assertEquals(-3f, pts.xz[2 * i + 1], 0.05f)
            assertTrue(pts.worldY[i] > 0.45f)
        }
        assertTrue(abs(pts.weights[0]) > 0f)
    }
}
