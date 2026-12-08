package app.wlanheatmap.ui

import android.app.Activity
import android.opengl.GLSurfaceView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import app.wlanheatmap.ScanUiState
import app.wlanheatmap.ScanViewModel
import app.wlanheatmap.ar.ArScanner

@Composable
fun ScanScreen(vm: ScanViewModel, state: ScanUiState, modifier: Modifier = Modifier) {
    val activity = LocalContext.current as Activity
    val lifecycleOwner = LocalLifecycleOwner.current
    val scanner = remember { ArScanner(activity, vm.grid, { vm.onFrame(it) }, { vm.addCorner(it) }) }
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

        // Fadenkreuz zum Anpeilen von Ecken
        Canvas(Modifier.fillMaxSize()) {
            val c = center
            val len = 18f
            drawLine(Color.White, c.copy(x = c.x - len), c.copy(x = c.x + len), strokeWidth = 3f)
            drawLine(Color.White, c.copy(y = c.y - len), c.copy(y = c.y + len), strokeWidth = 3f)
        }

        Surface(
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(state.ssid ?: "WLAN: –", style = MaterialTheme.typography.titleSmall)
                Text("Signal: ${state.rssiDbm?.let { "$it dBm" } ?: "–"}")
                Text("Messpunkte: ${state.samples.size}   Wände: ${state.walls.size + state.manualWalls.size}")
                Text("Tiefenerfassung: ${if (state.depthActive) "aktiv" else "nicht verfügbar / wartet"}")
                Text(
                    when {
                        state.arError != null -> state.arError
                        state.tracking -> "Tracking aktiv"
                        else -> "Suche Umgebung … Kamera langsam bewegen"
                    },
                )
            }
        }

        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.padding(8.dp)) {
                Text(
                    "Ecken gesetzt: ${state.corners.size} – Fadenkreuz auf Wandecke richten",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row {
                    Button(onClick = { scanner.requestCornerHit() }, enabled = state.tracking) {
                        Text("Ecke setzen")
                    }
                    OutlinedButton(
                        onClick = { vm.closeRoom() },
                        enabled = state.corners.size >= 2,
                        modifier = Modifier.padding(start = 8.dp),
                    ) { Text("Abschließen") }
                    OutlinedButton(
                        onClick = { vm.undoCorner() },
                        enabled = state.corners.isNotEmpty(),
                        modifier = Modifier.padding(start = 8.dp),
                    ) { Text("Zurück") }
                }
            }
        }
    }
}
