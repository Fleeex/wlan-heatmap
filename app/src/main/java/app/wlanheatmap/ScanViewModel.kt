package app.wlanheatmap

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.wlanheatmap.ar.FrameInfo
import app.wlanheatmap.model.ScanDiagnostics
import app.wlanheatmap.model.ScanExport
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import app.wlanheatmap.model.WifiSample
import app.wlanheatmap.plan.FloorPlanBuilder
import app.wlanheatmap.plan.RoomPolygon
import app.wlanheatmap.plan.RoomSnapper
import app.wlanheatmap.plan.WallDensityExtractor
import app.wlanheatmap.plan.WallEvidence
import app.wlanheatmap.wifi.WifiSampler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.hypot

data class ScanUiState(
    val tracking: Boolean = false,
    val depthActive: Boolean = false,
    val nnActive: Boolean = false,
    val floorY: Float? = null,
    val ceilingY: Float? = null,
    val hint: String? = null,
    val position: Vec2? = null,
    val rssiDbm: Int? = null,
    val ssid: String? = null,
    val samples: List<WifiSample> = emptyList(),
    /** Automatisch erkannte Wände (Tiefenpunkte bzw. Ebenen, nachbearbeitet). */
    val walls: List<Wall> = emptyList(),
    /** Per Ecken-Anpeilen erfasste Wände, an die Scandaten angepasst. */
    val manualWalls: List<Wall> = emptyList(),
    /** Ursprünglich gesetzte Ecken je Raum (Grundlage jeder Anpassung). */
    val manualRooms: List<List<Vec2>> = emptyList(),
    /** Aktuell gesetzte Ecken eines noch nicht abgeschlossenen Raums. */
    val corners: List<Vec2> = emptyList(),
    /** Laufweg, alle 20 cm ein Punkt. */
    val path: List<Vec2> = emptyList(),
    /** Grund, warum gerade kein WLAN-Wert kommt; null = alles in Ordnung. */
    val wifiProblem: String? = null,
    val arError: String? = null,
)

class ScanViewModel(app: Application) : AndroidViewModel(app) {
    private val wifi = WifiSampler(app)
    private val json = Json { prettyPrint = false; encodeDefaults = true }
    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state

    /** Kumulierte Wandbeweise aus Tiefenbild und KI; wird vom ArScanner befüllt. */
    val evidence = WallEvidence()

    private var planeWalls: List<Wall> = emptyList()
    private var planJob: Job? = null
    private var lastPlanVersion = -1
    private var lastPlanAtMs = 0L

    @Volatile
    private var planDirty = false

    /** Mindestabstand zwischen zwei Messpunkten in Metern. */
    private val sampleSpacingM = 0.5f

    private var lastWifiAtMs = 0L
    private var lastUiAtMs = 0L
    private var wifiReading: app.wlanheatmap.wifi.WifiReading? = null
    private var wifiProblem: String? = null
    private var wifiOk = 0
    private var wifiFailed = 0

    /** Wird pro AR-Frame (GL-Thread) aufgerufen. */
    fun onFrame(frame: FrameInfo) {
        val pos = frame.position
        if (!frame.tracking || pos == null) {
            if (!_state.value.tracking) return
            _state.update { it.copy(tracking = false, depthActive = frame.depthActive, nnActive = frame.nnActive) }
            return
        }
        planeWalls = frame.planeWalls
        val now = System.currentTimeMillis()
        // Android aktualisiert den RSSI ohnehin nur etwa sekündlich – öfter abfragen bringt nichts.
        if (now - lastWifiAtMs >= WIFI_INTERVAL_MS) {
            lastWifiAtMs = now
            wifiReading = wifi.read()
            if (wifiReading == null) wifiFailed++ else wifiOk++
            wifiProblem = if (wifiReading == null) wifi.problem() else null
        }
        val reading = wifiReading
        val last = _state.value.samples.lastOrNull()
        val moved = last == null || hypot(pos.x - last.pos.x, pos.y - last.pos.y) >= sampleSpacingM
        val sampleNow = moved && reading != null
        // UI nur ~10×/s neu zeichnen, außer es kommt ein Messpunkt dazu.
        if (!sampleNow && _state.value.tracking && now - lastUiAtMs < UI_INTERVAL_MS) {
            schedulePlanUpdate()
            return
        }
        lastUiAtMs = now
        _state.update {
            it.copy(
                tracking = true,
                depthActive = frame.depthActive,
                nnActive = frame.nnActive,
                floorY = frame.floorY,
                ceilingY = frame.ceilingY,
                position = pos,
                wifiProblem = wifiProblem,
                path = it.path.lastOrNull().let { lp ->
                    if (lp == null || hypot(pos.x - lp.x, pos.y - lp.y) >= 0.2f) it.path + pos else it.path
                },
                rssiDbm = reading?.rssiDbm ?: it.rssiDbm,
                ssid = reading?.ssid ?: it.ssid,
                samples = if (sampleNow) {
                    it.samples + WifiSample(pos, reading.rssiDbm, reading.linkSpeedMbps)
                } else {
                    it.samples
                },
            )
        }
        schedulePlanUpdate()
    }

    /** Berechnet den Grundriss höchstens alle 1,5 s und nur bei neuen Daten im Hintergrund. */
    private fun schedulePlanUpdate() {
        val now = System.currentTimeMillis()
        if (planJob?.isActive == true || now - lastPlanAtMs < 1500) return
        val version = evidence.version
        if (version == lastPlanVersion && planeWalls.isEmpty() && !planDirty) return
        planDirty = false
        lastPlanAtMs = now
        lastPlanVersion = version
        val hints = planeWalls
        val rooms = _state.value.manualRooms
        planJob = viewModelScope.launch(Dispatchers.Default) {
            val snapshot = evidence.snapshot()
            val map = snapshot?.let { WallDensityExtractor.densityMap(it) }
            // Gesetzte Räume an die Wanddichte anpassen; automatische Doppelungen ausblenden.
            val manual = rooms.flatMap { RoomSnapper.snap(RoomPolygon.fromCorners(it), map) }
            val auto = RoomSnapper.withoutDuplicates(FloorPlanBuilder.buildFromEvidence(snapshot, hints), manual)
            _state.update {
                // Nur übernehmen, wenn sich die Räume inzwischen nicht geändert haben
                if (it.manualRooms == rooms) it.copy(walls = auto, manualWalls = manual) else it.copy(walls = auto)
            }
        }
    }

    // ---------- Manuelles Hilfsmittel: Ecken anpeilen ----------

    fun addCorner(p: Vec2?) {
        if (p == null) return
        _state.update { it.copy(corners = it.corners + p, hint = null) }
    }

    fun setHint(message: String?) {
        _state.update { it.copy(hint = message) }
    }

    fun undoCorner() {
        _state.update { it.copy(corners = it.corners.dropLast(1)) }
    }

    /** 2 Ecken ergeben eine Wand, ab 3 Ecken einen geschlossenen Raum. */
    fun closeRoom() {
        _state.update {
            val c = it.corners
            if (c.size < 2) return@update it
            val walls = RoomPolygon.fromCorners(c)
            if (walls.isEmpty()) return@update it.copy(hint = "Wände zu kurz (unter 0,5 m) – Ecken weiter auseinander setzen.")
            it.copy(
                manualWalls = it.manualWalls + walls,
                manualRooms = it.manualRooms + listOf(c),
                corners = emptyList(),
                hint = if (walls.isEmpty()) {
                    "Wände zu kurz (unter 0,5 m) – Ecken weiter auseinander setzen."
                } else {
                    "Raum übernommen: ${walls.size} Wände – wird an die Scandaten angepasst."
                },
            )
        }
        planDirty = true
        lastPlanAtMs = 0L
    }

    fun setArError(message: String?) {
        _state.update { it.copy(arError = message) }
    }

    private companion object {
        const val WIFI_INTERVAL_MS = 1000L
        const val UI_INTERVAL_MS = 100L
    }

    override fun onCleared() {
        wifi.close()
    }

    fun reset() {
        wifiOk = 0
        wifiFailed = 0
        evidence.clear()
        planeWalls = emptyList()
        lastPlanVersion = -1
        _state.value = ScanUiState()
    }

    /** Speichert den Scan als JSON im app-eigenen Ordner und gibt die Datei zurück. */
    fun save(): File {
        val s = _state.value
        val export = ScanExport(
            ssid = s.ssid,
            createdAtMs = System.currentTimeMillis(),
            samples = s.samples,
            walls = s.walls,
            manualWalls = s.manualWalls,
            manualRooms = s.manualRooms,
            evidenceCellM = evidence.cellM,
            evidence = evidence.exportCells(),
            path = s.path,
            diagnostics = ScanDiagnostics(
                appBuild = app.wlanheatmap.update.Updater.currentBuild(getApplication()),
                androidSdk = android.os.Build.VERSION.SDK_INT,
                device = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
                floorY = s.floorY,
                ceilingY = s.ceilingY,
                depthActive = s.depthActive,
                nnActive = s.nnActive,
                wifiProblem = s.wifiProblem,
                wifiReadsOk = wifiOk,
                wifiReadsFailed = wifiFailed,
            ),
        )
        val app = getApplication<Application>()
        val dir = File(app.getExternalFilesDir(null) ?: app.filesDir, "scans").apply { mkdirs() }
        return File(dir, "scan-${export.createdAtMs}.json").also {
            it.writeText(json.encodeToString(export))
        }
    }
}
