package app.wlanheatmap.nn

import org.junit.Assert.assertEquals
import org.junit.Test

class BoundaryExtractorTest {
    private val w = 10
    private val h = 12

    /** Zeilen 0–2 Decke, 3–7 Wand, 8–11 Boden. */
    private fun room(): ByteArray = ByteArray(w * h) { i ->
        val y = i / w
        when {
            y < 3 -> Seg.CEILING
            y < 8 -> Seg.WALL
            else -> Seg.FLOOR
        }.toByte()
    }

    @Test
    fun findsFloorAndCeilingEdgesInEveryColumn() {
        val edges = BoundaryExtractor.extract(room(), w, h)
        assertEquals(w, edges.count { !it.onCeiling })
        assertEquals(w, edges.count { it.onCeiling })
        assertEquals(8f, edges.first { !it.onCeiling }.gy, 0.001f)
        assertEquals(3f, edges.first { it.onCeiling }.gy, 0.001f)
    }

    @Test
    fun furnitureInFrontOfWallFootProducesNoFloorEdge() {
        val c = room()
        // Stuhl (19) in Spalte 4 von Zeile 6 bis 9: verdeckt den Wandfuß
        for (y in 6..9) c[y * w + 4] = 19
        val edges = BoundaryExtractor.extract(c, w, h)
        assertEquals(w - 1, edges.count { !it.onCeiling })
        assertEquals(true, Seg.isFurniture(19))
    }
}
