package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RoomSnapperTest {
    /** Wandpunkte eines echten Raums 4 × 3 m (0..4, 0..3) als Dichtekarte. */
    private fun scannedRoom(
        corners: List<Vec2> = listOf(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f)),
        cam: Vec2 = Vec2(2f, 1.5f),
    ): DensityMap {
        val ev = WallEvidence()
        repeat(6) {
            val pts = ArrayList<Float>()
            for (i in corners.indices) {
                val a = corners[i]
                val b = corners[(i + 1) % corners.size]
                val len = hypot(b.x - a.x, b.y - a.y)
                var t = 0f
                while (t < len) {
                    pts += a.x + (b.x - a.x) * t / len
                    pts += a.y + (b.y - a.y) * t / len
                    t += 0.02f
                }
            }
            val arr = pts.toFloatArray()
            ev.addPoints(arr, arr.size / 2, cam.x, cam.y, 1f, 0.3f)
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

    @Test
    fun misplacedCornerInsideAWallIsRemoved() {
        // Wie im echten Scan: eine Ecke 40 cm innerhalb der oberen Wand erzeugt eine V-Kerbe
        val corners = listOf(Vec2(0f, 0f), Vec2(1.8f, 0.4f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f))
        val pruned = RoomSnapper.pruneCorners(corners, scannedRoom())
        assertEquals(4, pruned.size)
        assertTrue(pruned.none { it == Vec2(1.8f, 0.4f) })
    }

    @Test
    fun realLShapeCornerIsKept() {
        val l = listOf(Vec2(0f, 0f), Vec2(5f, 0f), Vec2(5f, 2f), Vec2(2f, 2f), Vec2(2f, 4f), Vec2(0f, 4f))
        val pruned = RoomSnapper.pruneCorners(l, scannedRoom(l, cam = Vec2(1f, 1f)))
        assertEquals(6, pruned.size)
    }

    @Test
    fun furnitureWallInsideRoomIsHidden() {
        val manual = room(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f))
        val sofa = Wall(Vec2(1.5f, 1.2f), Vec2(2.3f, 1.6f))
        val left = RoomSnapper.withoutDuplicates(listOf(sofa), manual, rooms = listOf(manual.map { it.a }))
        assertTrue(left.isEmpty())
    }

    @Test
    fun wallBehindRoomWallFromWindowIsRemoved() {
        val manual = room(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f))
        val behind = Wall(Vec2(1f, -0.6f), Vec2(3f, -0.65f)) // 60 cm hinter der Wand y = 0
        val otherRoom = Wall(Vec2(6f, 0f), Vec2(6f, 3f)) // eigene Wand weiter weg, quer
        val left = RoomSnapper.withoutThroughWindowWalls(listOf(behind, otherRoom), manual, listOf(manual.map { it.a }))
        assertEquals(listOf(otherRoom), left)
    }

    @Test
    fun crookedStubsAndWallsInsideRoomAreRemovedButAlignedNeighbourStays() {
        val manual = room(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f))
        val inside = Wall(Vec2(1f, 1f), Vec2(2f, 1.2f))
        val stub = Wall(Vec2(4f, 1f), Vec2(4.8f, 1.6f)) // 37° schräg, 1 m lang
        val neighbour = Wall(Vec2(6f, -1f), Vec2(6f, 3f)) // achsparallel, gehört zum Nachbarraum
        val left = RoomSnapper.cleanAutoWalls(listOf(inside, stub, neighbour), manual, listOf(manual.map { it.a }))
        assertEquals(listOf(neighbour), left)
    }

    @Test
    fun uncertainCornersFollowTheDataCertainOnesStay() {
        val map = scannedRoom()
        // Linke Wand 45 cm zu weit rechts gesetzt
        val manual = room(Vec2(0.45f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0.45f, 3f))
        val corners = manual.map { it.a }
        val unsure = RoomSnapper.optimize(manual, map, corners, listOf(0.4f, 0.05f, 0.05f, 0.4f))
        assertEquals("unsichere Ecke folgt den Daten", 0f, unsure[0].a.x, 0.08f)
        val sure = RoomSnapper.optimize(manual, map, corners, listOf(0.04f, 0.04f, 0.04f, 0.04f))
        assertEquals("sichere Ecke bleibt", 0.45f, sure[0].a.x, 0.06f)
    }

    @Test
    fun cornerUncertaintyGrowsWithDistanceAndFlatAngle() {
        fun ray(horiz: Float): app.wlanheatmap.model.CornerRay {
            val len = kotlin.math.hypot(horiz, 1.3f)
            return app.wlanheatmap.model.CornerRay(0f, 1.3f, 0f, horiz / len, -1.3f / len, 0f, ceiling = false)
        }
        val near = ray(1.0f).sigmaM(0f, null)!!
        val far = ray(4.0f).sigmaM(0f, null)!!
        assertTrue("nah $near", near < 0.1f)
        assertTrue("fern $far", far > 2 * near)
    }
}
