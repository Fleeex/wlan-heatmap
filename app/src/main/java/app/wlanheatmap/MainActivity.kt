package app.wlanheatmap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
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
                var granted by remember { mutableStateOf(hasPermissions()) }
                var tab by remember { mutableIntStateOf(0) }
                var confirmReset by remember { mutableStateOf(false) }
                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions(),
                ) { granted = hasPermissions() }

                LaunchedEffect(Unit) {
                    if (!granted) launcher.launch(PERMISSIONS)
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
                        Column(Modifier.padding(24.dp)) {
                            Text("Kamera- und Standortberechtigung werden benötigt (Standort verlangt Android für WLAN-Infos).")
                            Button(onClick = { launcher.launch(PERMISSIONS) }, modifier = Modifier.padding(top = 12.dp)) {
                                Text("Berechtigungen erteilen")
                            }
                            TextButton(onClick = {
                                startActivity(
                                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)),
                                )
                            }) { Text("App-Einstellungen öffnen") }
                        }
                    } else {
                        // ScanScreen bleibt im Hintergrund aktiv, damit das Tracking beim Tabwechsel nicht abbricht.
                        Box(Modifier.weight(1f)) {
                            ScanScreen(vm, state)
                            if (tab == 1) {
                                Surface(Modifier.fillMaxSize()) { HeatmapScreen(state) }
                            }
                        }
                        Row(Modifier.padding(8.dp)) {
                            OutlinedButton(onClick = { confirmReset = true }) { Text("Neu") }
                            Button(
                                onClick = { shareScan(vm.save()) },
                                modifier = Modifier.padding(start = 8.dp),
                                enabled = state.samples.isNotEmpty() || state.walls.isNotEmpty() || state.manualWalls.isNotEmpty(),
                            ) { Text("Speichern & teilen") }
                            TextButton(
                                onClick = { updateVm.check(manual = true) },
                                modifier = Modifier.padding(start = 8.dp),
                            ) { Text("Update suchen") }
                        }
                    }
                }

                if (confirmReset) {
                    AlertDialog(
                        onDismissRequest = { confirmReset = false },
                        title = { Text("Neuen Scan starten?") },
                        text = { Text("Messpunkte und Grundriss des aktuellen Scans werden verworfen. Vorher speichern?") },
                        confirmButton = {
                            TextButton(onClick = { vm.reset(); confirmReset = false }) { Text("Verwerfen") }
                        },
                        dismissButton = {
                            TextButton(onClick = { confirmReset = false }) { Text("Abbrechen") }
                        },
                    )
                }
            }
        }
    }

    private fun hasPermissions() = PERMISSIONS.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    /** Öffnet das Android-Teilen-Menü (Mail, Drive, Messenger …) für die gespeicherte Scan-Datei. */
    private fun shareScan(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/json")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Scan teilen"))
        Toast.makeText(this, "Gespeichert: ${file.name}", Toast.LENGTH_SHORT).show()
    }

    private companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
    }
}
