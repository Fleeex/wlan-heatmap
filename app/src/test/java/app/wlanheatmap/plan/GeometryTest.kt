package app.wlanheatmap.plan

import kotlin.math.tan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GeometryTest {
    /** OpenGL-Perspektive, spaltenweise. */
    private fun perspective(fovYDeg: Double, aspect: Double, near: Double, far: Double): DoubleArray {
        val f = 1.0 / tan(Math.toRadians(fovYDeg) / 2)
        return doubleArrayOf(
            f / aspect, 0.0, 0.0, 0.0,
            0.0, f, 0.0, 0.0,
            0.0, 0.0, (far + near) / (near - far), -1.0,
            0.0, 0.0, 2 * far * near / (near - far), 0.0,
        )
    }

    private fun translate(x: Double, y: Double, z: Double) = doubleArrayOf(
        1.0, 0.0, 0.0, 0.0,
        0.0, 1.0, 0.0, 0.0,
        0.0, 0.0, 1.0, 0.0,
        x, y, z, 1.0,
    )

    @Test
    fun inverseTimesOriginalIsIdentity() {
        val m = Mat4.multiply(perspective(60.0, 0.5, 0.1, 100.0), translate(0.3, -1.3, 2.0))
        val inv = Mat4.invert(m)
        assertNotNull(inv)
        val id = Mat4.multiply(m, inv!!)
        for (c in 0 until 4) for (r in 0 until 4) {
            assertEquals(if (c == r) 1.0 else 0.0, id[c * 4 + r], 1e-6)
        }
    }

    @Test
    fun rayBelowCenterHitsFloorAtExpectedDistance() {
        // Kamera auf 1,3 m Höhe, blickt in -Z, FOV 90° -> Bildmitte-unten (ndcY=-0.5): Richtung (0,-0.5,-1)
        val vp = Mat4.multiply(perspective(90.0, 1.0, 0.1, 100.0), translate(0.0, -1.3, 0.0))
        val ray = ViewRays(vp).ray(0.0, -0.5)!!
        val hit = ray.hitHorizontalPlane(0.0)!!
        assertEquals(0f, hit.x, 0.01f)
        assertEquals(-2.6f, hit.y, 0.02f)
    }

    @Test
    fun rayAboveCenterHitsCeilingButNotFloor() {
        val vp = Mat4.multiply(perspective(90.0, 1.0, 0.1, 100.0), translate(0.0, -1.3, 0.0))
        val ray = ViewRays(vp).ray(0.0, 0.5)!!
        assertNull(ray.hitHorizontalPlane(0.0)) // Boden liegt hinter dem Strahl
        val hit = ray.hitHorizontalPlane(2.5)!! // Decke 1,2 m über der Kamera -> 2,4 m voraus
        assertEquals(-2.4f, hit.y, 0.02f)
    }

    @Test
    fun projectionRoundTripMatchesNdc() {
        val vp = Mat4.multiply(perspective(90.0, 1.0, 0.1, 100.0), translate(0.0, -1.3, 0.0))
        val ndc = Mat4.projectToNdc(vp, 0.0, 0.0, -2.6)!!
        assertEquals(0.0, ndc[0], 1e-6)
        assertEquals(-0.5, ndc[1], 1e-6)
        assertNull(Mat4.projectToNdc(vp, 0.0, 0.0, 2.0)) // hinter der Kamera
    }
}
