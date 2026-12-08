package app.wlanheatmap.ui

import android.app.Activity
import android.opengl.GLSurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val scanner = remember { ArScanner(activity) { vm.onFrame(it) } }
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
        Surface(
            modifier = Modifier.align(Alignment.TopStart).padding(12.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
            shape = MaterialTheme.shapes.medium,
        ) {
            Column(Modifier.padding(12.dp)) {
                Text(state.ssid ?: "WLAN: –", style = MaterialTheme.typography.titleSmall)
                Text("Signal: ${state.rssiDbm?.let { "$it dBm" } ?: "–"}")
                Text("Messpunkte: ${state.samples.size}   Wände: ${state.walls.size}")
                Text(
                    when {
                        state.arError != null -> state.arError
                        state.tracking -> "Tracking aktiv – langsam durch die Räume gehen und Wände filmen"
                        else -> "Suche Umgebung … Kamera langsam bewegen"
                    },
                )
            }
        }
    }
}
