package app.wlanheatmap.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.wlanheatmap.ScanUiState
import app.wlanheatmap.heatmap.Heatmap
import app.wlanheatmap.model.Vec2
import kotlin.math.min

@Composable
fun HeatmapScreen(state: ScanUiState, modifier: Modifier = Modifier) {
    val points = remember(state.samples, state.walls, state.manualWalls) {
        state.samples.map { it.pos } +
            (state.walls + state.manualWalls).flatMap { listOf(it.a, it.b) }
    }
    val bounds = remember(points) { Heatmap.boundsOf(points) }
    if (bounds == null || state.samples.isEmpty()) {
        Box(modifier.fillMaxSize()) {
            Text("Noch keine Messdaten – im Tab „Scan“ durch die Wohnung gehen.",
                Modifier.align(Alignment.Center).padding(24.dp))
        }
        return
    }
    val grid = remember(state.samples, bounds) { Heatmap.render(state.samples, bounds) }
    val bitmap = remember(grid) {
        Bitmap.createBitmap(grid.pixels, grid.width, grid.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    Canvas(modifier.fillMaxSize().padding(8.dp)) {
        val scale = min(size.width / bounds.width, size.height / bounds.height)
        fun map(p: Vec2) = Offset((p.x - bounds.minX) * scale, (p.y - bounds.minY) * scale)

        drawImage(
            bitmap,
            dstOffset = IntOffset.Zero,
            dstSize = IntSize((bounds.width * scale).toInt(), (bounds.height * scale).toInt()),
        )
        state.walls.forEach {
            drawLine(Color.DarkGray, map(it.a), map(it.b), strokeWidth = 6f, cap = StrokeCap.Round)
        }
        state.manualWalls.forEach {
            drawLine(Color.Black, map(it.a), map(it.b), strokeWidth = 9f, cap = StrokeCap.Round)
        }
        state.corners.forEach { drawCircle(Color(0xFFFF9800), radius = 8f, center = map(it)) }
        state.samples.forEach { drawCircle(Color.White, radius = 4f, center = map(it.pos)) }
    }
}
