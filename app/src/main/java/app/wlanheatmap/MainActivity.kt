package app.wlanheatmap

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.wlanheatmap.export.ExportFormat
import app.wlanheatmap.ui.PlanScreen
import app.wlanheatmap.ui.ScanScreen
import app.wlanheatmap.ui.UpdateBanner
import app.wlanheatmap.update.UpdateViewModel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
                var dialog by remember { mutableStateOf<Dialog?>(null) }
                val launcher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestMultiplePermissions(),
                ) { granted = hasPermissions() }

                LaunchedEffect(Unit) {
                    if (!granted) launcher.launch(PERMISSIONS)
                    updateVm.check(manual = false)
                }

                Column(Modifier.fillMaxSize()) {
                    UpdateBanner(
                        state = updateState,
                        onDownload = { updateVm.download() },
                        onInstall = { updateVm.install() },
                        onDismiss = { updateVm.dismiss() },
                    )
                    TopBar(state, onProject = { dialog = Dialog.Projects }, onFloor = { dialog = it }, onSwitchFloor = vm::switchFloor)
                    TabRow(selectedTabIndex = tab) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Scannen") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Plan") })
                    }
                    if (!granted) {
                        Column(Modifier.padding(24.dp)) {
                            Text("Kamera- und Standortberechtigung werden benötigt (Standort verlangt Android für WLAN-Infos).")
                            Button(onClick = { launcher.launch(PERMISSIONS) }, modifier = Modifier.padding(top = 12.dp)) {
                                Text("Berechtigungen erteilen")
                            }
                            TextButton(onClick = {
                                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                            }) { Text("App-Einstellungen öffnen") }
                        }
                    } else {
                        // Scan-Ansicht bleibt aktiv, damit das Tracking beim Tabwechsel nicht abbricht.
                        Box(Modifier.weight(1f)) {
                            ScanScreen(vm, state)
                            if (tab == 1) {
                                Surface(Modifier.fillMaxSize()) {
                                    PlanScreen(
                                        state = state,
                                        onRenameRoom = vm::renameRoom,
                                        onDeleteRoom = vm::deleteRoom,
                                        onDeleteOpening = vm::deleteOpening,
                                        onExport = { formats, heat -> exportAndShare(formats, heat) },
                                    )
                                }
                            }
                        }
                    }
                }

                when (val d = dialog) {
                    Dialog.Projects -> ProjectsDialog(
                        current = vm.currentProject.id,
                        projects = vm.projects(),
                        onOpen = { vm.openProject(it); dialog = null },
                        onNew = { dialog = Dialog.TextInput("Neues Projekt", "") { name -> vm.newProject(name) } },
                        onRename = { dialog = Dialog.TextInput("Projekt umbenennen", state.projectName) { vm.renameProject(it) } },
                        onDelete = { id, name -> dialog = Dialog.Confirm("„$name“ löschen?", "Alle Etagen und Räume dieses Projekts gehen verloren.") { vm.deleteProject(id) } },
                        onRaw = { share(listOf(vm.exportRawScan()), "application/json"); dialog = null },
                        onUpdate = { updateVm.check(manual = true); dialog = null },
                        onDismiss = { dialog = null },
                    )
                    is Dialog.TextInput -> TextInputDialog(d.title, d.initial, onConfirm = { d.onConfirm(it); dialog = null }, onDismiss = { dialog = null })
                    is Dialog.Confirm -> AlertDialog(
                        onDismissRequest = { dialog = null },
                        title = { Text(d.title) },
                        text = { Text(d.text) },
                        confirmButton = { TextButton(onClick = { d.onConfirm(); dialog = null }) { Text("Löschen") } },
                        dismissButton = { TextButton(onClick = { dialog = null }) { Text("Abbrechen") } },
                    )
                    Dialog.AddFloor -> TextInputDialog("Etage hinzufügen", "", onConfirm = { vm.addFloor(it); dialog = null }, onDismiss = { dialog = null })
                    Dialog.RenameFloor -> TextInputDialog(
                        "Etage umbenennen",
                        state.floorNames.getOrElse(state.floorIndex) { "" },
                        onConfirm = { vm.renameFloor(it); dialog = null },
                        onDismiss = { dialog = null },
                    )
                    Dialog.DeleteFloor -> AlertDialog(
                        onDismissRequest = { dialog = null },
                        title = { Text("Etage „${state.floorNames.getOrElse(state.floorIndex) { "" }}“ löschen?") },
                        text = { Text("Räume, Türen, Fenster und Messdaten dieser Etage gehen verloren.") },
                        confirmButton = { TextButton(onClick = { vm.deleteFloor(); dialog = null }) { Text("Löschen") } },
                        dismissButton = { TextButton(onClick = { dialog = null }) { Text("Abbrechen") } },
                    )
                    null -> Unit
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        vm.saveNow()
    }

    private fun exportAndShare(formats: List<ExportFormat>, withHeatmap: Boolean) {
        try {
            val files = formats.map { vm.export(it, withHeatmap) }
            share(files, if (formats.size == 1) formats[0].mime else "*/*")
        } catch (e: Exception) {
            Toast.makeText(this, "Export fehlgeschlagen: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    /** Öffnet das Android-Teilen-Menü für eine oder mehrere Dateien. */
    private fun share(files: List<File>, mime: String) {
        val uris = ArrayList(files.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it) })
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
            .setType(mime)
            .putExtra(Intent.EXTRA_SUBJECT, files.joinToString { it.name })
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Teilen"))
    }

    private fun hasPermissions() = PERMISSIONS.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private companion object {
        val PERMISSIONS = arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

private sealed interface Dialog {
    data object Projects : Dialog
    data object AddFloor : Dialog
    data object RenameFloor : Dialog
    data object DeleteFloor : Dialog
    class TextInput(val title: String, val initial: String, val onConfirm: (String) -> Unit) : Dialog
    class Confirm(val title: String, val text: String, val onConfirm: () -> Unit) : Dialog
}

/** Projektname (öffnet die Projektliste) und Etagenwahl. */
@Composable
private fun TopBar(state: ScanUiState, onProject: () -> Unit, onFloor: (Dialog) -> Unit, onSwitchFloor: (Int) -> Unit) {
    var floorMenu by remember { mutableStateOf(false) }
    val vmFloors = state.floorNames
    Surface(tonalElevation = 2.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = onProject, modifier = Modifier.weight(1f)) {
                Text("▤ ${state.projectName}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
            }
            Box {
                AssistChip(onClick = { floorMenu = true }, label = { Text("${vmFloors.getOrElse(state.floorIndex) { "–" }} ▾") })
                DropdownMenu(expanded = floorMenu, onDismissRequest = { floorMenu = false }) {
                    vmFloors.forEachIndexed { i, name ->
                        DropdownMenuItem(
                            text = { Text(if (i == state.floorIndex) "✓ $name" else name) },
                            onClick = { floorMenu = false; onSwitchFloor(i) },
                        )
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("Etage hinzufügen") }, onClick = { floorMenu = false; onFloor(Dialog.AddFloor) })
                    DropdownMenuItem(text = { Text("Etage umbenennen") }, onClick = { floorMenu = false; onFloor(Dialog.RenameFloor) })
                    if (vmFloors.size > 1) {
                        DropdownMenuItem(text = { Text("Etage löschen") }, onClick = { floorMenu = false; onFloor(Dialog.DeleteFloor) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ProjectsDialog(
    current: String,
    projects: List<app.wlanheatmap.project.ProjectStore.Summary>,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onRename: () -> Unit,
    onDelete: (String, String) -> Unit,
    onRaw: () -> Unit,
    onUpdate: () -> Unit,
    onDismiss: () -> Unit,
) {
    val fmt = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Projekte") },
        text = {
            Column {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(projects, key = { it.id }) { p ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(if (p.id == current) "✓ ${p.name}" else p.name, style = MaterialTheme.typography.bodyLarge)
                                Text("${p.floors} Etage(n) · ${fmt.format(Date(p.updatedAtMs))}", style = MaterialTheme.typography.bodySmall)
                            }
                            if (p.id != current) TextButton(onClick = { onOpen(p.id) }) { Text("Öffnen") }
                            TextButton(onClick = { onDelete(p.id, p.name) }) { Text("✕") }
                        }
                    }
                }
                HorizontalDivider()
                TextButton(onClick = onRename) { Text("Aktuelles Projekt umbenennen") }
                TextButton(onClick = onRaw) { Text("Rohdaten des Scans teilen") }
                TextButton(onClick = onUpdate) { Text("Nach App-Update suchen") }
            }
        },
        confirmButton = { Button(onClick = onNew) { Text("Neues Projekt") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
    )
}

@Composable
private fun TextInputDialog(title: String, initial: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text("OK") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
