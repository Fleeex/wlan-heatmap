package app.wlanheatmap.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DepthModelTest {
    @Test
    fun nearPointsWeighMoreThanFarOnes() {
        assertEquals(1f, DepthModel.weight(2f, 255), 1e-4f)
        assertTrue(DepthModel.weight(1f, 255) > 2f)
        assertTrue(DepthModel.weight(4f, 255) < 0.15f)
        assertTrue(DepthModel.weight(2f, 128) < 0.6f)
        assertTrue(DepthModel.weight(0.3f, 255) <= 3f)
    }

    @Test
    fun wallIsVerticalFloorAndCeilingAreNot() {
        // Wand: Ebene z = -2 (Punkte variieren in x und y)
        val wall = DepthModel.verticalComponent(
            -0.1f, 1f, -2f, 0.1f, 1f, -2f,
            0f, 1.1f, -2f, 0f, 0.9f, -2f,
        )
        assertNotNull(wall)
        assertTrue(wall!! < 0.05f)
        // Decke: Ebene y = 2.5 (Punkte variieren in x und z)
        val ceiling = DepthModel.verticalComponent(
            -0.1f, 2.5f, -2f, 0.1f, 2.5f, -2f,
            0f, 2.5f, -2.1f, 0f, 2.5f, -1.9f,
        )
        assertTrue(ceiling!! > 0.95f)
        assertTrue(wall < DepthModel.MAX_VERTICAL_NORMAL && ceiling > DepthModel.MAX_VERTICAL_NORMAL)
    }

    @Test
    fun occupancyPosteriorBehaves() {
        assertTrue(DepthModel.occupancy(0f, 0f) < 0.5f) // Prior: eher frei
        assertTrue(DepthModel.occupancy(20f, 0f) > 0.9f)
        assertTrue(DepthModel.occupancy(5f, 100f) < 0.2f)
    }

    @Test
    fun furnitureShareIsFusedOverObservations() {
        assertEquals(0f, DepthModel.furnitureShare(0f, 0f), 0f)
        assertEquals(0.25f, DepthModel.furnitureShare(1f, 3f), 1e-6f)
    }
}
