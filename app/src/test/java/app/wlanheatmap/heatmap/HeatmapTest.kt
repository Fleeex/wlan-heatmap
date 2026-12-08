package app.wlanheatmap.heatmap

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.WifiSample
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HeatmapTest {
    private fun s(x: Float, y: Float, rssi: Int) = WifiSample(Vec2(x, y), rssi, 100)

    @Test
    fun idwReturnsSampleValueAtSamplePosition() {
        val v = Heatmap.idw(listOf(s(0f, 0f, -55), s(3f, 0f, -80)), 0f, 0f)
        assertEquals(-55f, v!!, 0.001f)
    }

    @Test
    fun idwInterpolatesBetweenSamples() {
        val v = Heatmap.idw(listOf(s(0f, 0f, -50), s(2f, 0f, -70)), 1f, 0f)
        assertEquals(-60f, v!!, 0.001f)
    }

    @Test
    fun idwIsNullFarFromAllSamples() {
        assertNull(Heatmap.idw(listOf(s(0f, 0f, -50)), 10f, 10f))
    }

    @Test
    fun colorScaleEndpoints() {
        val bad = Heatmap.colorFor(-95f, alpha = 255)
        val good = Heatmap.colorFor(-40f, alpha = 255)
        assertEquals(230, (bad shr 16) and 0xFF) // rot
        assertEquals(0, (bad shr 8) and 0xFF)
        assertEquals(0, (good shr 16) and 0xFF) // grün
        assertEquals(200, (good shr 8) and 0xFF)
    }

    @Test
    fun renderProducesGridWithCoverageNearSamples() {
        val samples = listOf(s(1f, 1f, -60))
        val b = Heatmap.boundsOf(samples.map { it.pos })
        assertNotNull(b)
        val grid = Heatmap.render(samples, b!!)
        assert(grid.pixels.any { it != 0 })
    }
}
