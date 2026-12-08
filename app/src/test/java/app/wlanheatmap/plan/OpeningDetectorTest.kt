package app.wlanheatmap.plan

import app.wlanheatmap.model.Opening
import app.wlanheatmap.model.OpeningType
import app.wlanheatmap.model.PlanMath
import app.wlanheatmap.model.Transform2
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningDetectorTest {
    private fun line(x0: Float, x1: Float, z: Float, step: Float = 0.02f): FloatArray {
        val n = ((x1 - x0) / step).toInt()
        return FloatArray(2 * n) { if (it % 2 == 0) x0 + (it / 2) * step else z }
    }

    @Test
    fun doorOnWallIsDetectedWithItsWidth() {
        val ev = WallEvidence()
        val wall = line(0f, 5f, 0f)
        repeat(4) { ev.addPoints(wall, wall.size / 2, 2.5f, 2f, 1f, 0f) }
        val door = line(2f, 2.9f, 0f)
        repeat(4) { ev.addOpeningPoints(door, door.size / 2, isDoor = true) }
        val found = OpeningDetector.detect(listOf(Wall(Vec2(0f, 0f), Vec2(5f, 0f))), ev.snapshot())
        assertEquals(1, found.size)
        val d = found[0]
        assertEquals(OpeningType.DOOR, d.type)
        assertEquals(0.9f, d.widthM, 0.12f)
        assertEquals(2.45f, (d.a.x + d.b.x) / 2, 0.1f)
    }

    @Test
    fun wallWithoutOpeningEvidenceHasNoOpenings() {
        val ev = WallEvidence()
        val wall = line(0f, 5f, 0f)
        ev.addPoints(wall, wall.size / 2, 2.5f, 2f, 1f, 0f)
        assertTrue(OpeningDetector.detect(listOf(Wall(Vec2(0f, 0f), Vec2(5f, 0f))), ev.snapshot()).isEmpty())
    }

    @Test
    fun manualOpeningSnapsOntoNearestWall() {
        val walls = listOf(Wall(Vec2(0f, 0f), Vec2(4f, 0f)), Wall(Vec2(4f, 0f), Vec2(4f, 3f)))
        val (a, b) = OpeningDetector.snapToWall(Vec2(1f, 0.2f), Vec2(1.9f, -0.15f), walls)
        assertEquals(0f, a.y, 1e-5f)
        assertEquals(0f, b.y, 1e-5f)
        assertEquals(1.9f, b.x, 1e-5f)
    }

    @Test
    fun autoOpeningOverlappingManualIsDropped() {
        val manual = listOf(Opening("m", OpeningType.DOOR, Vec2(1f, 0f), Vec2(2f, 0f)))
        val auto = listOf(
            Opening("a1", OpeningType.DOOR, Vec2(1.1f, 0f), Vec2(1.9f, 0f), auto = true),
            Opening("a2", OpeningType.WINDOW, Vec2(3f, 0f), Vec2(4f, 0f), auto = true),
        )
        assertEquals(listOf("m", "a2"), OpeningDetector.merge(manual, auto).map { it.id })
    }

    @Test
    fun evidenceSurvivesExportAndImportWithTransform() {
        val ev = WallEvidence()
        val wall = line(0f, 3f, 1f)
        ev.addPoints(wall, wall.size / 2, 1.5f, 3f, 1f, 0f)
        val t = Transform2(angleRad = 0.5f, tx = 2f, tz = -1f)
        val cells = ev.exportCells(t)
        val back = WallEvidence()
        back.importCells(cells, t.inverse())
        val s = back.snapshot()!!
        assertTrue("Zellen: ${s.hitCells}", s.hitCells >= 50)
        // Punkt auf der ursprünglichen Wand muss wieder Treffer haben
        val i = ((1.5f - s.originX) / s.cellM).toInt()
        val j = ((1f - s.originZ) / s.cellM).toInt()
        var sum = 0f
        for (dj in -1..1) for (di in -1..1) sum += s.hits[(j + dj) * s.w + (i + di)]
        assertTrue(sum > 0f)
        assertEquals(12f, PlanMath.area(listOf(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f))), 1e-4f)
    }
}
