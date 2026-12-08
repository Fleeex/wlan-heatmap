package app.wlanheatmap.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.wlanheatmap.ScanUiState
import app.wlanheatmap.heatmap.Heatmap
import app.wlanheatmap.model.Vec2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

/** Grundriss mit WLAN-Heatmap, Farblegende, Maßstab, eigener Position; Zoom/Verschieben per Geste, Antippen zeigt dBm. */
@Composable
fun HeatmapScreen(state: ScanUiState, modifier: Modifier = Modifier) {
    val allWalls = state.walls + state.manualWalls
    val bounds = remember(state.samples, state.walls, state.manualWalls, state.corners) {
        Heatmap.boundsOf(
            state.samples.map { it.pos } + allWalls.flatMap { listOf(it.a, it.b) } + state.corners,
        )
    }
    if (bounds == null) {
        Box(modifier.fillMaxSize()) {
            Text(
                "Noch nichts erfasst – im Tab „Scan“ durch die Wohnung gehen oder Ecken setzen.",
                Modifier.align(Alignment.Center).padding(24.dp),
            )
        }
        return
    }

    // Interpolation kann bei vielen Messpunkten dauern -> im Hintergrund rechnen.
    val bitmap by produceState<ImageBitmap?>(null, state.samples, bounds) {
        value = if (state.samples.isEmpty()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                val grid = Heatmap.render(state.samples, bounds)
                Bitmap.createBitmap(grid.pixels, grid.width, grid.height, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
        }
    }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var probe by remember { mutableStateOf<Pair<Vec2, Float?>?>(null) }

    Box(modifier.fillMaxSize()) {
        Canvas(
            Modifier
                .fillMaxSize()
                .padding(8.dp)
                .pointerInput(Unit) {
                    detectTransformGestures { _, p, z, _ ->
                        zoom = (zoom * z).coerceIn(0.5f, 8f)
                        pan += p
                    }
                }
                .pointerInput(bounds, state.samples) {
                    detectTapGestures { tap ->
                        val base = min(size.width / bounds.width, size.height / bounds.height)
                        val s = base * zoom
                        val world = Vec2((tap.x - pan.x) / s + bounds.minX, (tap.y - pan.y) / s + bounds.minY)
                        probe = world to Heatmap.idw(state.samples, world.x, world.y)
                    }
                },
        ) {
            val scale = min(size.width / bounds.width, size.height / bounds.height)
            fun map(p: Vec2) = Offset((p.x - bounds.minX) * scale, (p.y - bounds.minY) * scale)

            withTransform({
                translate(pan.x, pan.y)
                scale(zoom, zoom, pivot = Offset.Zero)
            }) {
                bitmap?.let {
                    drawImage(
                        it,
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize((bounds.width * scale).roundToInt(), (bounds.height * scale).roundToInt()),
                        filterQuality = FilterQuality.Low,
                    )
                }
                val w = 3.dp.toPx() / zoom
                state.walls.forEach { drawLine(Color.DarkGray, map(it.a), map(it.b), strokeWidth = w, cap = StrokeCap.Round) }
                state.manualWalls.forEach { drawLine(Color.Black, map(it.a), map(it.b), strokeWidth = w * 1.5f, cap = StrokeCap.Round) }
                state.corners.forEach { drawCircle(Color(0xFFFF9800), radius = 4.dp.toPx() / zoom, center = map(it)) }
                state.path.zipWithNext { a, b ->
                    drawLine(Color(0x991565C0), map(a), map(b), strokeWidth = 1.5.dp.toPx() / zoom)
                }
                state.samples.forEach { drawCircle(Color.White.copy(alpha = 0.7f), radius = 2.dp.toPx() / zoom, center = map(it.pos)) }
                state.position?.let {
                    drawCircle(Color.White, radius = 7.dp.toPx() / zoom, center = map(it))
                    drawCircle(Color(0xFF1565C0), radius = 5.dp.toPx() / zoom, center = map(it))
                }
                probe?.let { drawCircle(Color.Black, radius = 5.dp.toPx() / zoom, center = map(it.first)) }
            }

            // Maßstab: 1 m (unten links, folgt dem Zoom)
            val meter = scale * zoom
            val y0 = size.height - 8.dp.toPx()
            val x0 = 8.dp.toPx()
            drawLine(Color.Black, Offset(x0, y0), Offset(x0 + meter, y0), strokeWidth = 3.dp.toPx())
            drawLine(Color.Black, Offset(x0, y0 - 5.dp.toPx()), Offset(x0, y0), strokeWidth = 2.dp.toPx())
            drawLine(Color.Black, Offset(x0 + meter, y0 - 5.dp.toPx()), Offset(x0 + meter, y0), strokeWidth = 2.dp.toPx())
        }
        Text("1 m", Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 18.dp), style = MaterialTheme.typography.labelSmall)

        Legend(Modifier.align(Alignment.TopEnd).padding(12.dp))

        Column(Modifier.align(Alignment.TopStart).padding(12.dp)) {
            probe?.let { (_, v) ->
                Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), shape = MaterialTheme.shapes.small) {
                    Text(
                        if (v == null) "Keine Messung in der Nähe" else "≈ ${v.roundToInt()} dBm · ${quality(v)}",
                        Modifier.padding(8.dp),
                    )
                }
            }
            if (zoom != 1f || pan != Offset.Zero) {
                TextButton(onClick = { zoom = 1f; pan = Offset.Zero }) { Text("Ansicht zurücksetzen") }
            }
        }

        if (state.samples.isEmpty()) {
            Text(
                "Noch keine WLAN-Messpunkte – die Heatmap erscheint, sobald Messwerte vorliegen.",
                Modifier.align(Alignment.BottomCenter).padding(16.dp),
            )
        }
    }
}

private fun quality(dbm: Float) = when {
    dbm >= -55 -> "sehr gut"
    dbm >= -67 -> "gut"
    dbm >= -75 -> "mäßig"
    dbm >= -85 -> "schwach"
    else -> "kaum nutzbar"
}

@Composable
private fun Legend(modifier: Modifier = Modifier) {
    val steps = (Heatmap.RSSI_BAD..Heatmap.RSSI_GOOD step 5).map { Color(Heatmap.colorFor(it.toFloat(), alpha = 255)) }
    Surface(modifier, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), shape = MaterialTheme.shapes.small) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${Heatmap.RSSI_GOOD} dBm", style = MaterialTheme.typography.labelSmall)
            Row {
                Box(
                    Modifier
                        .width(14.dp)
                        .height(120.dp)
                        .background(Brush.verticalGradient(steps.reversed())),
                )
            }
            Text("${Heatmap.RSSI_BAD} dBm", style = MaterialTheme.typography.labelSmall)
        }
    }
}
