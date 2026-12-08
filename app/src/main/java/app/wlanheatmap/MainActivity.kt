package app.wlanheatmap

import android.Manifest
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.TextButton
import app.wlanheatmap.ui.HeatmapScreen
import app.wlanheatmap.ui.ScanScreen
import app.wlanheatmap.ui.UpdateBanner
import app.wlanheatmap.update.UpdateViewModel

class MainActivity : ComponentActivity() {
    private val vm: ScanViewModel by viewModels()
    private val updateVm: UpdateViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                val state by vm.state.collectAsStateWithLifecycle()
                val updateState by updateVm.state.collectAsStateWithLifecycle()
                var granted by remember { mutableStateOf(false) }
                var tab by remember { mutableIntStateOf(0) }
                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions(),
                ) { result -> granted = result.values.all { it } }

                LaunchedEffect(Unit) {
                    launcher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION))
                }

                LaunchedEffect(Unit) { updateVm.check(manual = false) }

                Column(Modifier.fillMaxSize()) {
                    UpdateBanner(
                        state = updateState,
                        onDownload = { updateVm.download() },
                        onInstall = { updateVm.install() },
                        onDismiss = { updateVm.dismiss() },
                    )
                    TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Scan") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Heatmap") })
                    }
                    if (!granted) {
                        Text("Kamera- und Standortberechtigung werden benötigt (Standort braucht Android für WLAN-Infos).",
                            Modifier.padding(24.dp))
                    } else {
                        // ScanScreen bleibt im Hintergrund aktiv, damit das Tracking beim Tabwechsel nicht abbricht.
                        Box(Modifier.weight(1f)) {
                            ScanScreen(vm, state)
                            if (tab == 1) {
                                Surface(Modifier.fillMaxSize()) { HeatmapScreen(state) }
                            }
                        }
                        Row(Modifier.padding(8.dp)) {
                            OutlinedButton(onClick = { vm.reset() }) { Text("Neu starten") }
                            Button(
                                onClick = {
                                    val f = vm.save()
                                    Toast.makeText(this@MainActivity, "Gespeichert: ${f.name}", Toast.LENGTH_LONG).show()
                                },
                                modifier = Modifier.padding(start = 8.dp),
                                enabled = state.samples.isNotEmpty(),
                            ) { Text("Speichern") }
                            TextButton(
                                onClick = { updateVm.check(manual = true) },
                                modifier = Modifier.padding(start = 8.dp),
                            ) { Text("Update suchen") }
                        }
                    }
                }
            }
        }
    }
}
