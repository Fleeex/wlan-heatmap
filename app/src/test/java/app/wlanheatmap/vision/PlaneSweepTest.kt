package app.wlanheatmap.vision

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaneSweepTest {
    private val w = 160
    private val h = 120

    private fun pose(x: Float, z: Float, yaw: Float): FloatArray {
        val c = cos(yaw)
        val s = sin(yaw)
        return floatArrayOf(c, 0f, -s, 0f, 0f, 1f, 0f, 0f, s, 0f, c, 0f, x, 1.3f, z, 1f)
    }

    /** Rendert eine Wand bei z = −3 mit Muster f(x, y); [flat] = weiße Wand ohne Struktur. */
    private fun render(view: PinholeView, flat: Boolean): GrayImage {
        val px = ByteArray(w * h)
        val dir = FloatArray(3)
        for (v in 0 until h) for (u in 0 until w) {
            view.rayDir(u + 0.5f, v + 0.5f, dir)
            var g = 30f
            if (dir[2] < -1e-3f) {
                val t = (-3f - view.camZ) / dir[2]
                val x = view.camX + dir[0] * t
                val y = view.camY + dir[1] * t
                g = if (flat) 200f else 128f + 60f * sin(7f * x) * cos(5f * y) + 40f * sin(13f * x + 3f * y)
            }
            px[v * w + u] = g.toInt().coerceIn(0, 255).toByte()
        }
        return GrayImage(w, h, px)
    }

    private fun keyframes(flat: Boolean) = listOf(
        Triple(-1.2f, 0f, -0.3f), Triple(0f, 0.3f, 0f), Triple(1.2f, 0f, 0.3f), Triple(0.5f, 0.8f, 0.15f),
    ).map { (x, z, yaw) ->
        val view = PinholeView(110f, 110f, w / 2f, h / 2f, pose(x, z, yaw))
        Keyframe(render(view, flat), view)
    }

    @Test
    fun wrongWallPositionIsCorrectedByStereo() {
        // Hypothese 20 cm zu nah an der Kamera (z = −2,8 statt −3); Wand von links nach rechts
        val guess = Wall(Vec2(-1.5f, -2.8f), Vec2(1.5f, -2.8f))
        val r = PlaneSweep.refine(guess, floorY = 0f, keyframes = keyframes(flat = false))
        assertNotNull(r)
        assertEquals(-3f, r!!.wall.a.y, 0.03f)
        assertTrue(r.views >= 3)
    }

    @Test
    fun textureLessWallGivesNoResult() {
        val guess = Wall(Vec2(-1.5f, -2.8f), Vec2(1.5f, -2.8f))
        assertNull(PlaneSweep.refine(guess, 0f, keyframes(flat = true)))
    }

    @Test
    fun keyframeStoreKeepsOnlyDistinctViews() {
        val store = KeyframeStore(max = 3)
        val img = GrayImage(2, 2, ByteArray(4))
        fun kf(x: Float, yaw: Float) = Keyframe(img, PinholeView(1f, 1f, 1f, 1f, pose(x, 0f, yaw)))
        assertTrue(store.offer(kf(0f, 0f)))
        assertTrue(!store.offer(kf(0.1f, 0.05f)))
        assertTrue(store.offer(kf(0.5f, 0f)))
        assertTrue(store.offer(kf(0.5f, 0.5f)))
        assertTrue(store.offer(kf(1.5f, 0.5f)))
        assertEquals(3, store.size)
    }
}
