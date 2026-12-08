package app.wlanheatmap.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.wlanheatmap.ScanUiState
import app.wlanheatmap.export.ExportFormat
import app.wlanheatmap.export.Layer
import app.wlanheatmap.export.PlanDrawingBuilder
import app.wlanheatmap.export.VectorExport
import app.wlanheatmap.heatmap.Heatmap
import app.wlanheatmap.model.Floor
import app.wlanheatmap.model.Opening
import app.wlanheatmap.model.OpeningType
import app.wlanheatmap.model.PlanMath
import app.wlanheatmap.model.Room
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.min
import kotlin.math.roundToInt

private data class Layers(
    val dimensions: Boolean = true,
    val wifi: Boolean = false,
    val autoWalls: Boolean = true,
    val path: Boolean = false,
)

/**
 * Gebäudeplan der aktuellen Etage: Räume mit Maßen und Flächen, Türen, Fenster, automatische Wände.
 * WLAN-Heatmap, Laufweg usw. sind zuschaltbare Ebenen. Antippen wählt Raum oder Öffnung aus.
 */
@Composable
fun PlanScreen(
    state: ScanUiState,
    onRenameRoom: (String, String) -> Unit,
    onDeleteRoom: (String) -> Unit,
    onDeleteOpening: (String) -> Unit,
    onExport: (List<ExportFormat>, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var layers by remember { mutableStateOf(Layers()) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    var selectedRoom by remember { mutableStateOf<String?>(null) }
    var selectedOpening by remember { mutableStateOf<String?>(null) }
    var probe by remember { mutableStateOf<Float?>(null) }
    var showExport by remember { mutableStateOf(false) }
    var renameRoom by remember { mutableStateOf<Room?>(null) }

    val floor = remember(state.rooms, state.openings, state.walls, layers.autoWalls) {
        Floor("view", "view", rooms = state.rooms, openings = state.openings, autoWalls = if (layers.autoWalls) state.walls else emptyList())
    }
    val drawing = remember(floor, layers.dimensions) { PlanDrawingBuilder.build(floor, showDimensions = layers.dimensions) }
    val bounds = remember(drawing, state.samples, state.position) {
        val pts = drawing.lines.flatMap { listOf(it.a, it.b) } + state.samples.map { it.pos } + listOfNotNull(state.position)
        Heatmap.boundsOf(pts, paddingM = 0.8f)
    }
    val heat by produceState<ImageBitmap?>(null, state.samples, bounds, layers.wifi) {
        value = if (!layers.wifi || state.samples.isEmpty() || bounds == null) {
            null
        } else {
            withContext(Dispatchers.Default) {
                val g = Heatmap.render(state.samples, bounds)
                Bitmap.createBitmap(g.pixels, g.width, g.height, Bitmap.Config.ARGB_8888).asImageBitmap()
            }
        }
    }
    val measurer = rememberTextMeasurer()

    Column(modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(layers.dimensions, { layers = layers.copy(dimensions = !layers.dimensions) }, { Text("Maße") })
            FilterChip(layers.autoWalls, { layers = layers.copy(autoWalls = !layers.autoWalls) }, { Text("Auto-Wände") })
            FilterChip(layers.wifi, { layers = layers.copy(wifi = !layers.wifi) }, { Text("WLAN") })
            FilterChip(layers.path, { layers = layers.copy(path = !layers.path) }, { Text("Laufweg") })
        }

        Box(Modifier.weight(1f).fillMaxWidth().background(Color.White)) {
            if (bounds == null) {
                Text(
                    "Noch kein Plan – im Tab „Scannen“ Ecken setzen oder Wände filmen.",
                    Modifier.align(Alignment.Center).padding(24.dp),
                    color = Color.DarkGray,
                )
            } else {
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .padding(8.dp)
                        .pointerInput(Unit) {
                            detectTransformGestures { _, p, z, _ ->
                                zoom = (zoom * z).coerceIn(0.3f, 12f)
                                pan += p
                            }
                        }
                        .pointerInput(bounds, state.rooms, state.openings, state.samples) {
                            detectTapGestures { tap ->
                                val base = min(size.width / bounds.width, size.height / bounds.height)
                                val s = base * zoom
                                val w = Vec2((tap.x - pan.x) / s + bounds.minX, (tap.y - pan.y) / s + bounds.minY)
                                val op = state.openings.minByOrNull { PlanMath.distToSegment(w, Wall(it.a, it.b)) }
                                    ?.takeIf { PlanMath.distToSegment(w, Wall(it.a, it.b)) < 0.3f }
                                selectedOpening = op?.id
                                selectedRoom = if (op == null) state.rooms.firstOrNull { inside(w, it.corners) }?.id else null
                                probe = if (layers.wifi) Heatmap.idw(state.samples, w.x, w.y) else null
                            }
                        },
                ) {
                    val scale = min(size.width / bounds.width, size.height / bounds.height)
                    fun map(p: Vec2) = Offset((p.x - bounds.minX) * scale, (p.y - bounds.minY) * scale)
                    withTransform({
                        translate(pan.x, pan.y)
                        scale(zoom, zoom, pivot = Offset.Zero)
                    }) {
                        heat?.let {
                            drawImage(
                                it,
                                dstOffset = IntOffset.Zero,
                                dstSize = IntSize((bounds.width * scale).roundToInt(), (bounds.height * scale).roundToInt()),
                                filterQuality = FilterQuality.Low,
                            )
                        }
                        // Raumflächen leicht einfärben, ausgewählter Raum kräftiger
                        state.rooms.filter { it.corners.size >= 3 }.forEach { r ->
                            val path = Path().apply {
                                val first = map(r.corners[0])
                                moveTo(first.x, first.y)
                                r.corners.drop(1).forEach { val q = map(it); lineTo(q.x, q.y) }
                                close()
                            }
                            val alpha = if (r.id == selectedRoom) 0.35f else if (heat != null) 0f else 0.12f
                            drawPath(path, Color(0xFF90CAF9).copy(alpha = alpha))
                        }
                        if (layers.path) {
                            state.path.zipWithNext { a, b ->
                                drawLine(Color(0x991565C0), map(a), map(b), strokeWidth = 1.5.dp.toPx() / zoom)
                            }
                        }
                        if (layers.wifi) {
                            state.samples.forEach { drawCircle(Color.White, radius = 2.dp.toPx() / zoom, center = map(it.pos)) }
                        }
                        for (l in drawing.lines) {
                            val selected = state.openings.any { it.id == selectedOpening && onOpening(l.a, it) }
                            drawLine(
                                if (selected) Color.Magenta else Color(android.graphics.Color.parseColor(VectorExport.color(l.layer))),
                                map(l.a), map(l.b),
                                strokeWidth = maxOf(1.dp.toPx() / zoom, l.widthM * scale),
                                cap = StrokeCap.Round,
                            )
                        }
                        for (t in drawing.texts) {
                            val px = t.sizeM * scale * zoom
                            if (px < 7f) continue
                            val style = TextStyle(
                                fontSize = (px / zoom).toSp(),
                                color = Color(android.graphics.Color.parseColor(VectorExport.color(t.layer))),
                                fontWeight = if (t.layer == Layer.LABEL) FontWeight.Bold else FontWeight.Normal,
                            )
                            val layout = measurer.measure(t.text, style)
                            val c = map(t.pos)
                            rotate(t.angleDeg, pivot = c) {
                                drawText(layout, topLeft = Offset(c.x - layout.size.width / 2f, c.y - layout.size.height / 2f))
                            }
                        }
                        state.position?.let {
                            drawCircle(Color.White, radius = 6.dp.toPx() / zoom, center = map(it))
                            drawCircle(Color(0xFF1565C0), radius = 4.dp.toPx() / zoom, center = map(it))
                        }
                    }
                    // Maßstab 1 m
                    val meter = scale * zoom
                    val y0 = size.height - 6.dp.toPx()
                    drawLine(Color.Black, Offset(0f, y0), Offset(meter, y0), strokeWidth = 3.dp.toPx())
                }
                Text("1 m", Modifier.align(Alignment.BottomStart).padding(start = 10.dp, bottom = 14.dp), style = MaterialTheme.typography.labelSmall)
                if (layers.wifi) Legend(Modifier.align(Alignment.TopEnd).padding(10.dp))
                if (zoom != 1f || pan != Offset.Zero) {
                    TextButton(
                        onClick = { zoom = 1f; pan = Offset.Zero },
                        modifier = Modifier.align(Alignment.TopStart),
                    ) { Text("Ansicht zurücksetzen") }
                }
            }
        }

        // Auswahl / Zusammenfassung
        Surface(tonalElevation = 2.dp) {
            Column(Modifier.fillMaxWidth().padding(10.dp)) {
                val room = state.rooms.firstOrNull { it.id == selectedRoom }
                val opening = state.openings.firstOrNull { it.id == selectedOpening }
                when {
                    room != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(room.name, style = MaterialTheme.typography.titleMedium)
                            Text(
                                "${PlanMath.squareMeters(room.areaM2)} · Umfang ${PlanMath.meters(room.walls.sumOf { PlanMath.length(it).toDouble() }.toFloat())}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        TextButton(onClick = { renameRoom = room }) { Text("Umbenennen") }
                        TextButton(onClick = { onDeleteRoom(room.id); selectedRoom = null }) { Text("Löschen") }
                    }
                    opening != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${if (opening.type == OpeningType.DOOR) "Tür" else "Fenster"} · ${PlanMath.meters(opening.widthM)}" +
                                if (opening.auto) " · automatisch erkannt" else "",
                            Modifier.weight(1f),
                        )
                        if (!opening.auto) TextButton(onClick = { onDeleteOpening(opening.id); selectedOpening = null }) { Text("Löschen") }
                    }
                    else -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${state.rooms.size} Räume · ${PlanMath.squareMeters(state.totalAreaM2)} · " +
                                "${state.openings.count { it.type == OpeningType.DOOR }} Türen · " +
                                "${state.openings.count { it.type == OpeningType.WINDOW }} Fenster" +
                                (probe?.let { " · ≈ ${it.roundToInt()} dBm" } ?: ""),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Button(onClick = { showExport = true }, enabled = bounds != null) { Text("Export") }
                    }
                }
            }
        }
    }

    renameRoom?.let { r ->
        var text by remember(r.id) { mutableStateOf(r.name) }
        AlertDialog(
            onDismissRequest = { renameRoom = null },
            title = { Text("Raum umbenennen") },
            text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") }) },
            confirmButton = { TextButton(onClick = { onRenameRoom(r.id, text); renameRoom = null }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { renameRoom = null }) { Text("Abbrechen") } },
        )
    }

    if (showExport) {
        val chosen = remember { mutableStateListOf(ExportFormat.PDF) }
        var withHeat by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showExport = false },
            title = { Text("Plan exportieren") },
            text = {
                Column {
                    ExportFormat.entries.forEach { f ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(f in chosen, { if (it) chosen += f else chosen -= f })
                            Text(f.label)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(withHeat, { withHeat = it }, enabled = state.samples.isNotEmpty())
                        Text("WLAN-Heatmap einzeichnen (PDF/PNG)")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onExport(chosen.toList(), withHeat); showExport = false }, enabled = chosen.isNotEmpty()) {
                    Text("Exportieren & teilen")
                }
            },
            dismissButton = { TextButton(onClick = { showExport = false }) { Text("Abbrechen") } },
        )
    }
}

private fun onOpening(p: Vec2, o: Opening) =
    PlanMath.distToSegment(p, Wall(o.a, o.b)) < 0.05f || kotlin.math.hypot(p.x - o.a.x, p.y - o.a.y) < 0.05f

private fun inside(p: Vec2, poly: List<Vec2>): Boolean {
    if (poly.size < 3) return false
    var inside = false
    var j = poly.size - 1
    for (i in poly.indices) {
        val a = poly[i]
        val b = poly[j]
        if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
        j = i
    }
    return inside
}

@Composable
private fun Legend(modifier: Modifier = Modifier) {
    val steps = (Heatmap.RSSI_BAD..Heatmap.RSSI_GOOD step 5).map { Color(Heatmap.colorFor(it.toFloat(), alpha = 255)) }
    Surface(modifier, color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), shape = MaterialTheme.shapes.small) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${Heatmap.RSSI_GOOD} dBm", style = MaterialTheme.typography.labelSmall)
            Box(Modifier.width(14.dp).height(100.dp).background(Brush.verticalGradient(steps.reversed())))
            Text("${Heatmap.RSSI_BAD} dBm", style = MaterialTheme.typography.labelSmall)
        }
    }
}
