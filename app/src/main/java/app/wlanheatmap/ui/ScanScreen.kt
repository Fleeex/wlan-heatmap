package app.wlanheatmap.ui

import android.app.Activity
import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.wlanheatmap.ScanUiState
import app.wlanheatmap.ScanViewModel
import app.wlanheatmap.AlignState
import app.wlanheatmap.Tool
import app.wlanheatmap.model.PlanMath
import app.wlanheatmap.ar.ArScanner
import app.wlanheatmap.ar.CornerMode
import app.wlanheatmap.ar.DepthCollector
import androidx.compose.ui.graphics.asImageBitmap
import app.wlanheatmap.nn.SegmentationRunner

@Composable
fun ScanScreen(vm: ScanViewModel, state: ScanUiState, modifier: Modifier = Modifier) {
    val activity = LocalContext.current as Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    var details by remember { mutableStateOf(false) }
    var debugView by remember { mutableStateOf(false) }
    var debugBitmap by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var depthStats by remember { mutableStateOf("") }
    var showHeightDialog by remember { mutableStateOf(false) }
    val scanner = remember {
        ArScanner(
            activity = activity,
            evidence = vm.evidence,
            vision = vm.vision,
            onFrame = { vm.onFrame(it) },
            onCorner = { vm.onAimed(it) },
            onHint = { vm.setHint(it) },
        )
    }
    val glView = remember {
        GLSurfaceView(activity).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setEGLConfigChooser(8, 8, 8, 8, 16, 0)
            setRenderer(scanner)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
            setWillNotDraw(false)
        }
    }

    // Gespeicherte Deckenhöhe einer geladenen Etage an den Scanner geben
    LaunchedEffect(state.pendingCeilingHeight) {
        state.pendingCeilingHeight?.let {
            scanner.setCeilingHeight(it)
            vm.ceilingHeightConsumed()
        }
    }

    // KI-Tiefenmodell im Hintergrund laden (einmal pro App-Start)
    LaunchedEffect(Unit) {
        if (vm.vision.mono == null) {
            vm.vision.mono = withContext(Dispatchers.Default) {
                app.wlanheatmap.vision.MonoDepthRunner.create(activity.applicationContext)
            }
        }
    }

    // KI-Modell (~15 MB) im Hintergrund laden, damit der Start nicht ruckelt.
    LaunchedEffect(scanner) {
        scanner.segmenter = withContext(Dispatchers.Default) { SegmentationRunner.create(activity.applicationContext) }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    vm.setArError(scanner.onResume())
                    glView.onResume()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    glView.onPause()
                    scanner.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            scanner.close()
        }
    }

    Box(modifier.fillMaxSize()) {
        AndroidView(factory = { glView }, modifier = Modifier.fillMaxSize())
        // Debug-Ansicht: was die KI im Bild erkennt (grau Wand, braun Boden, hellblau Decke,
        // türkis Fenster, grün Tür, rot Möbel) und wie viele Tiefenpunkte als Wand zählen
        LaunchedEffect(debugView) {
            scanner.segmenter?.debugEnabled = debugView
            while (debugView) {
                scanner.segmenter?.debugMask?.let { m ->
                    debugBitmap = android.graphics.Bitmap.createBitmap(m.pixels, m.w, m.h, android.graphics.Bitmap.Config.ARGB_8888)
                        .asImageBitmap()
                }
                depthStats = "Tiefe: ${DepthCollector.lastWallPoints} Wandpunkte · ${DepthCollector.lastRejectedNormal} schräg · ${DepthCollector.lastRejectedHeight} Höhe\n" +
                    "Kanten: ${vm.vision.lastEdges} im Bild, ${vm.edges.bearings} gesamt · Schlüsselbilder ${vm.vision.keyframes.size}\n" +
                    "KI-Tiefe: ${if (vm.vision.mono == null) "nicht geladen" else vm.vision.monoState} · Stereo: ${vm.vision.stereoWalls} Wände bestätigt"
                kotlinx.coroutines.delay(400)
            }
            debugBitmap = null
        }
        if (debugView) {
            debugBitmap?.let {
                androidx.compose.foundation.Image(
                    bitmap = it,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = androidx.compose.ui.layout.ContentScale.FillBounds,
                )
            }
        }
        Crosshair(Modifier.fillMaxSize())

        // Oben links: eine Statuszeile, Details nur auf Tipp
        Surface(
            modifier = Modifier.align(Alignment.TopStart).padding(10.dp).clickable { details = !details },
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                Text(
                    (
                        state.arError ?: if (!state.tracking) {
                            "Suche Umgebung … Kamera langsam bewegen"
                        } else {
                            "${state.rooms.size} Räume · ${PlanMath.squareMeters(state.totalAreaM2)}" +
                                if (!state.floorDetected) " · Boden?" else ""
                        }
                        ) + if (details) " ▴" else " ▾",
                    style = MaterialTheme.typography.labelLarge,
                )
                if (details) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Switch(checked = debugView, onCheckedChange = { debugView = it })
                        Text(" KI-/Tiefen-Ansicht", style = MaterialTheme.typography.bodySmall)
                    }
                    if (debugView) {
                        Text(depthStats, style = MaterialTheme.typography.bodySmall)
                        Text("grau Wand · braun Boden · hellblau Decke · türkis Fenster · grün Tür · rot Möbel", style = MaterialTheme.typography.labelSmall)
                    }
                    Text(
                        state.wifiProblem?.let { "WLAN: $it" }
                            ?: "WLAN: ${state.ssid ?: "–"} · ${state.rssiDbm?.let { "$it dBm" } ?: "–"} · ${state.samples.size} Messpunkte",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text("Wände: ${state.walls.size + state.manualWalls.size}", style = MaterialTheme.typography.bodySmall)
                    Text(
                        "Tiefe: ${if (state.depthActive) "aktiv" else "–"}  ·  KI: ${if (state.nnActive) "aktiv" else "–"}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "Decke: " + if (state.floorY != null && state.ceilingY != null) {
                            "%.2f m".format(state.ceilingY - state.floorY)
                        } else {
                            "unbekannt"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        if (showHeightDialog) {
            CeilingHeightDialog(
                initial = if (state.floorY != null && state.ceilingY != null) state.ceilingY - state.floorY else 2.5f,
                onConfirm = {
                    scanner.setCeilingHeight(it)
                    showHeightDialog = false
                },
                onDismiss = { showHeightDialog = false },
            )
        }

        // Oben rechts: Live-Karte
        MiniPlan(state, Modifier.align(Alignment.TopEnd).padding(10.dp).size(130.dp))

        // Unten: Hinweis + Bedienung (liegt unterhalb des Fadenkreuzes)
        Column(
            Modifier.align(Alignment.BottomCenter).padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            state.hint?.let {
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.padding(bottom = 6.dp),
                ) { Text(it, Modifier.padding(8.dp), style = MaterialTheme.typography.bodySmall) }
            }
            AlignBanner(state, vm)
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                shape = MaterialTheme.shapes.medium,
            ) {
                Column(Modifier.padding(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Tool.entries.forEach { t ->
                            FilterChip(
                                selected = state.tool == t,
                                onClick = { vm.setTool(t) },
                                label = { Text(t.label, style = MaterialTheme.typography.labelMedium) },
                            )
                        }
                    }
                    if (state.tool == Tool.CEILING_CORNER) {
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                "Decke: " + if (state.floorY != null && state.ceilingY != null) {
                                    "%.2f m".format(state.ceilingY - state.floorY)
                                } else {
                                    "unbekannt"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(onClick = { scanner.requestMeasureCeiling() }, enabled = state.tracking) {
                                Text("Messen")
                            }
                            TextButton(onClick = { showHeightDialog = true }) { Text("Eingeben") }
                        }
                    }
                    val isCorner = state.tool == Tool.FLOOR_CORNER || state.tool == Tool.CEILING_CORNER
                    Text(
                        when {
                            isCorner -> "Ecken: ${state.corners.size} – Fadenkreuz auf die ${state.tool.label} richten"
                            state.pendingOpening == null -> "Fadenkreuz auf eine Kante der/des ${state.tool.label} richten"
                            else -> "Andere Kante anpeilen"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                scanner.requestCorner(if (state.tool == Tool.CEILING_CORNER) CornerMode.CEILING else CornerMode.FLOOR)
                            },
                            enabled = state.tracking,
                            modifier = Modifier.weight(1f),
                        ) { Text("Setzen") }
                        if (isCorner) {
                            OutlinedButton(
                                onClick = { vm.closeRoom() },
                                enabled = state.corners.size >= 2,
                                modifier = Modifier.weight(1f),
                            ) { Text("Raum fertig") }
                        }
                        TextButton(
                            onClick = { vm.undo() },
                            enabled = state.corners.isNotEmpty() || state.pendingOpening != null,
                        ) { Text("↩") }
                    }
                }
            }
        }
    }
}

/** Hinweis und Bedienung, solange eine gespeicherte Etage noch nicht auf die neue Sitzung ausgerichtet ist. */
@Composable
private fun AlignBanner(state: ScanUiState, vm: ScanViewModel) {
    if (state.align != AlignState.SEARCHING && state.align != AlignState.UNCERTAIN) return
    Surface(
        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.95f),
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.padding(bottom = 6.dp),
    ) {
        Column(Modifier.padding(8.dp)) {
            if (state.align == AlignState.SEARCHING) {
                Text(
                    "Ausrichtung läuft – bereits gescannte Wände filmen. Neue Daten werden erst nach der Ausrichtung gespeichert.",
                    style = MaterialTheme.typography.bodySmall,
                )
            } else {
                Text(
                    "Vorschlag (${(state.alignShare * 100).toInt()} % Übereinstimmung) – lila Linien in der Karte prüfen.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (state.align == AlignState.UNCERTAIN) {
                    Button(onClick = { vm.acceptAlignCandidate() }) { Text("Passt") }
                    OutlinedButton(onClick = { vm.nextAlignCandidate() }) { Text("Anderer") }
                }
                TextButton(onClick = { vm.skipAlignmentAsNewFloor() }) { Text("Als neue Etage") }
            }
        }
    }
}

@Composable
private fun CeilingHeightDialog(initial: Float, onConfirm: (Float) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("%.2f".format(initial).replace('.', ',')) }
    val value = text.replace(',', '.').toFloatOrNull()
    val valid = value != null && value in 1.8f..6f
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Deckenhöhe") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text("Höhe über dem Boden (m)") },
                singleLine = true,
                isError = !valid,
                supportingText = { if (!valid) Text("1,80 bis 6,00 m") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            )
        },
        confirmButton = { TextButton(onClick = { value?.let(onConfirm) }, enabled = valid) { Text("Übernehmen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Fadenkreuz mit dunkler Kontur, damit es auf hellen und dunklen Wänden erkennbar bleibt. */
@Composable
private fun Crosshair(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val c = center
        val ring = 16.dp.toPx()
        val inner = 8.dp.toPx()
        val outer = 36.dp.toPx()
        val dirs = listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))
        fun draw(color: Color, width: Float) {
            drawCircle(color, radius = ring, center = c, style = Stroke(width))
            dirs.forEach { d -> drawLine(color, c + d * (ring + inner / 2), c + d * outer, strokeWidth = width) }
        }
        draw(Color.Black, 6.dp.toPx())
        draw(Color.White, 3.dp.toPx())
        drawCircle(Color.Black, radius = 5.dp.toPx(), center = c)
        drawCircle(Color.Red, radius = 3.dp.toPx(), center = c)
    }
}
