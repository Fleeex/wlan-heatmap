package app.wlanheatmap.plan

import app.wlanheatmap.model.Transform2
import app.wlanheatmap.model.Vec2
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertTrue
import org.junit.Test

class AlignmentSolverTest {
    /** Unsymmetrischer Grundriss: L-Form mit Innenwand. */
    private val walls = listOf(
        Vec2(0f, 0f) to Vec2(6f, 0f), Vec2(6f, 0f) to Vec2(6f, 3f), Vec2(6f, 3f) to Vec2(2.5f, 3f),
        Vec2(2.5f, 3f) to Vec2(2.5f, 5f), Vec2(2.5f, 5f) to Vec2(0f, 5f), Vec2(0f, 5f) to Vec2(0f, 0f),
        Vec2(4f, 0f) to Vec2(4f, 1.8f),
    )

    private fun evidence(t: Transform2, keep: (Vec2) -> Boolean = { true }): WallEvidence {
        val ev = WallEvidence()
        val pts = ArrayList<Float>()
        for ((a, b) in walls) {
            val len = hypot(b.x - a.x, b.y - a.y)
            var s = 0f
            while (s < len) {
                val p = Vec2(a.x + (b.x - a.x) * s / len, a.y + (b.y - a.y) * s / len)
                if (keep(p)) {
                    val q = t.apply(p)
                    pts += q.x
                    pts += q.y
                }
                s += 0.02f
            }
        }
        val arr = pts.toFloatArray()
        repeat(3) { ev.addPoints(arr, arr.size / 2, 0f, 0f, 1f, 0f) }
        return ev
    }

    @Test
    fun findsTransformOfPartialRescan() {
        val floor = AlignmentSolver.strongPoints(evidence(Transform2.IDENTITY).exportCells())
        // Neue Sitzung: anderes Koordinatensystem (gedreht + verschoben), nur ein Teil gescannt
        val sessionFromFloor = Transform2(angleRad = 1.1f, tx = -3.2f, tz = 4.7f)
        val session = evidence(sessionFromFloor) { it.x < 4.5f }.snapshot()!!
        val results = AlignmentSolver.solve(floor, AlignmentSolver.strongPoints(session))
        assertTrue(AlignmentSolver.isConfident(results))
        val found = results.first().transform
        // Probe: Punkte der Sitzung landen wieder auf den Etagen-Koordinaten
        for (p in listOf(Vec2(1f, 0f), Vec2(2.5f, 4f), Vec2(4f, 1f))) {
            val back = found.apply(sessionFromFloor.apply(p))
            assertTrue("$p -> $back", hypot(back.x - p.x, back.y - p.y) < 0.15f)
        }
    }

    @Test
    fun transformInverseRoundTrip() {
        val t = Transform2(0.7f, 1.5f, -2f)
        val p = Vec2(3f, 4f)
        val q = t.inverse().apply(t.apply(p))
        assertTrue(abs(q.x - p.x) < 1e-4f && abs(q.y - p.y) < 1e-4f)
    }
}
