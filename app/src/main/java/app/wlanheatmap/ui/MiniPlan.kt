package app.wlanheatmap.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import app.wlanheatmap.ScanUiState
import app.wlanheatmap.model.OpeningType
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.plan.RoomPolygon
import kotlin.math.max
import kotlin.math.min

/** Kleine Live-Karte im Scan-Tab: Räume, Wände, Öffnungen, gesetzte Ecken, Ausrichtungsvorschlag, Position. */
@Composable
fun MiniPlan(state: ScanUiState, modifier: Modifier = Modifier) {
    Surface(modifier, color = Color.Black.copy(alpha = 0.55f), shape = MaterialTheme.shapes.medium) {
        Canvas(Modifier.fillMaxSize().padding(6.dp)) {
            val pts = ArrayList<Vec2>()
            (state.walls + state.manualWalls + state.alignPreview).forEach { pts += it.a; pts += it.b }
            pts += state.corners
            state.position?.let { pts += it }
            if (pts.isEmpty()) return@Canvas

            val minX = pts.minOf { it.x }
            val maxX = pts.maxOf { it.x }
            val minY = pts.minOf { it.y }
            val maxY = pts.maxOf { it.y }
            val span = max(max(maxX - minX, maxY - minY), 4f) + 1f
            val scale = min(size.width, size.height) / span
            val ox = (size.width - (maxX - minX) * scale) / 2
            val oy = (size.height - (maxY - minY) * scale) / 2
            fun map(p: Vec2) = Offset(ox + (p.x - minX) * scale, oy + (p.y - minY) * scale)

            state.alignPreview.forEach {
                drawLine(Color(0xFFCE93D8), map(it.a), map(it.b), strokeWidth = 2.dp.toPx())
            }
            state.walls.forEach {
                drawLine(Color.LightGray, map(it.a), map(it.b), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            state.manualWalls.forEach {
                drawLine(Color.White, map(it.a), map(it.b), strokeWidth = 4.dp.toPx(), cap = StrokeCap.Round)
            }
            state.openings.forEach {
                val c = if (it.type == OpeningType.DOOR) Color(0xFF81C784) else Color(0xFF64B5F6)
                drawLine(c, map(it.a), map(it.b), strokeWidth = 4.dp.toPx())
            }
            // Vorschau, wie der Raum bei „Raum fertig“ übernommen wird
            if (state.corners.size >= 3) {
                RoomPolygon.fromCorners(state.corners).forEach {
                    drawLine(Color(0xFFFF9800), map(it.a), map(it.b), strokeWidth = 2.dp.toPx())
                }
            } else {
                state.corners.zipWithNext().forEach { (a, b) ->
                    drawLine(Color(0xFFFF9800), map(a), map(b), strokeWidth = 2.dp.toPx())
                }
            }
            state.corners.forEach { drawCircle(Color(0xFFFF9800), radius = 4.dp.toPx(), center = map(it)) }
            state.pendingOpening?.let { drawCircle(Color(0xFF81C784), radius = 5.dp.toPx(), center = map(it)) }
            // Ecken-Kandidaten aus den senkrechten Kanten
            state.edgePeaks.take(30).forEach { drawCircle(Color.Yellow, radius = 2.5.dp.toPx(), center = map(it.pos)) }
            state.position?.let { drawCircle(Color.Cyan, radius = 5.dp.toPx(), center = map(it)) }
        }
    }
}
