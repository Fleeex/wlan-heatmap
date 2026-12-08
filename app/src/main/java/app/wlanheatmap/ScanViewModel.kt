package app.wlanheatmap

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.wlanheatmap.ar.FrameInfo
import app.wlanheatmap.export.ExportFormat
import app.wlanheatmap.export.PlanExporter
import app.wlanheatmap.model.CornerRay
import app.wlanheatmap.model.Floor
import app.wlanheatmap.model.Opening
import app.wlanheatmap.model.OpeningType
import app.wlanheatmap.model.Project
import app.wlanheatmap.model.Room
import app.wlanheatmap.model.ScanDiagnostics
import app.wlanheatmap.model.ScanExport
import app.wlanheatmap.model.Transform2
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import app.wlanheatmap.model.WifiSample
import app.wlanheatmap.plan.AlignResult
import app.wlanheatmap.plan.CornerPeak
import app.wlanheatmap.plan.EdgeEvidence
import app.wlanheatmap.vision.VisionPipeline
import app.wlanheatmap.plan.AlignmentSolver
import app.wlanheatmap.plan.FloorPlanBuilder
import app.wlanheatmap.plan.OpeningDetector
import app.wlanheatmap.plan.RoomPolygon
import app.wlanheatmap.plan.RoomSnapper
import app.wlanheatmap.plan.WallDensityExtractor
import app.wlanheatmap.plan.WallEvidence
import app.wlanheatmap.project.ProjectStore
import app.wlanheatmap.wifi.WifiSampler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.hypot

/** Was ein Tipp auf „Setzen“ erfasst. */
enum class Tool(val label: String) {
    FLOOR_CORNER("Bodenecke"),
    CEILING_CORNER("Deckenecke"),
    DOOR("Tür"),
    WINDOW("Fenster"),
}

enum class AlignState { NOT_NEEDED, SEARCHING, UNCERTAIN, ALIGNED }

/** Raum dieser Sitzung: entweder aus angepeilten Strahlen (wird laufend korrigiert) oder fest (geladen). */
data class SessionRoom(
    val id: String,
    val name: String,
    val rays: List<CornerRay>? = null,
    val fixed: List<Vec2>? = null,
    /** Geladene Räume: gemessene Ecken mit Unsicherheit – werden mit neuen Daten weiter optimiert. */
    val measured: List<Vec2>? = null,
    val sigmas: List<Float>? = null,
)

data class SessionOpening(val id: String, val type: OpeningType, val rays: List<CornerRay>? = null, val fixed: Pair<Vec2, Vec2>? = null)

data class ScanUiState(
    val projectName: String = "",
    val floorNames: List<String> = emptyList(),
    val floorIndex: Int = 0,
    val tracking: Boolean = false,
    val depthActive: Boolean = false,
    val nnActive: Boolean = false,
    val floorY: Float? = null,
    val ceilingY: Float? = null,
    val floorDetected: Boolean = false,
    val hint: String? = null,
    val position: Vec2? = null,
    val rssiDbm: Int? = null,
    val ssid: String? = null,
    val wifiProblem: String? = null,
    val arError: String? = null,
    /** Alles in Sitzungs-Koordinaten (nach der Ausrichtung inkl. der geladenen Etage). */
    val rooms: List<Room> = emptyList(),
    val walls: List<Wall> = emptyList(),
    val openings: List<Opening> = emptyList(),
    val samples: List<WifiSample> = emptyList(),
    val path: List<Vec2> = emptyList(),
    val tool: Tool = Tool.FLOOR_CORNER,
    val cornerRays: List<CornerRay> = emptyList(),
    val corners: List<Vec2> = emptyList(),
    /** Erster Punkt einer Tür/eines Fensters, solange der zweite fehlt. */
    val pendingOpening: Vec2? = null,
    val align: AlignState = AlignState.NOT_NEEDED,
    val alignShare: Float = 0f,
    /** Vorschau der gespeicherten Etage mit dem aktuellen Ausrichtungsvorschlag. */
    val alignPreview: List<Wall> = emptyList(),
    /** Beim Laden einer Etage: Deckenhöhe an den Scanner geben. */
    val pendingCeilingHeight: Float? = null,
    val lastSavedMs: Long = 0L,
    /** Ecken-Kandidaten aus der Kanten-Triangulation (Sitzungs-Koordinaten). */
    val edgePeaks: List<CornerPeak> = emptyList(),
) {
    val manualWalls: List<Wall> get() = rooms.flatMap { it.walls }
    val totalAreaM2: Float get() = rooms.sumOf { it.areaM2.toDouble() }.toFloat()
}

class ScanViewModel(app: Application) : AndroidViewModel(app) {
    private val wifi = WifiSampler(app)
    private val store = ProjectStore(app)
    private val json = Json { prettyPrint = false; encodeDefaults = true }
    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state

    /** Kumulierte Wandbeweise in Sitzungs-Koordinaten; wird vom ArScanner befüllt. */
    val evidence = WallEvidence()

    /** Triangulierte senkrechte Kanten und zusätzliche Bildauswertung (Kanten, KI-Tiefe, Stereo). */
    val edges = EdgeEvidence()
    val vision = VisionPipeline(evidence, edges)

    private var project: Project
    private var floorIndex = 0

    // Sitzung (nur der Main-Thread schreibt)
    @Volatile private var sessionRooms: List<SessionRoom> = emptyList()
    @Volatile private var sessionOpenings: List<SessionOpening> = emptyList()
    private var pendingOpeningRay: CornerRay? = null
    @Volatile private var suppressed: List<Vec2> = emptyList()

    // Ausrichtung Sitzung -> Etage
    private var alignT = Transform2.IDENTITY
    private var alignRef: AlignmentSolver.Points? = null
    private var alignCandidates: List<AlignResult> = emptyList()
    private var alignCandidateIdx = 0
    private var lastAlignAtMs = 0L

    private var planeWalls: List<Wall> = emptyList()
    private var planJob: Job? = null
    private var lastPlanVersion = -1
    private var lastPlanAtMs = 0L
    @Volatile private var planDirty = false
    private var lastPlanHeights: Pair<Float?, Float?> = null to null
    private var dirtySinceSave = false
    private var lastSaveAtMs = 0L

    private val sampleSpacingM = 0.5f
    private var lastWifiAtMs = 0L
    private var lastUiAtMs = 0L
    private var wifiReading: app.wlanheatmap.wifi.WifiReading? = null
    private var wifiProblem: String? = null
    private var wifiOk = 0
    private var wifiFailed = 0

    init {
        project = store.lastOpenedId()?.let { runCatching { store.load(it) }.getOrNull() }
            ?: store.list().firstOrNull()?.let { store.load(it.id) }
            ?: ProjectStore.newProject("Mein Zuhause").also { store.save(it) }
        store.setLastOpened(project.id)
        startFloor(0)
    }

    // ---------- Frames ----------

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
                floorDetected = frame.floorDetected,
                corners = projectRays(it.cornerRays, frame.floorY, frame.ceilingY),
                pendingOpening = pendingOpeningRay?.project(frame.floorY, frame.ceilingY),
                position = pos,
                wifiProblem = wifiProblem,
                path = it.path.lastOrNull().let { lp ->
                    if (lp == null || hypot(pos.x - lp.x, pos.y - lp.y) >= 0.2f) it.path + pos else it.path
                },
                rssiDbm = reading?.rssiDbm ?: it.rssiDbm,
                ssid = reading?.ssid ?: it.ssid,
                samples = if (sampleNow) it.samples + WifiSample(pos, reading.rssiDbm, reading.linkSpeedMbps) else it.samples,
            )
        }
        if (sampleNow) dirtySinceSave = true
        schedulePlanUpdate()
    }

    // ---------- Grundriss berechnen ----------

    private fun schedulePlanUpdate() {
        val now = System.currentTimeMillis()
        if (planJob?.isActive == true || now - lastPlanAtMs < PLAN_INTERVAL_MS) return
        val version = evidence.version
        val st = _state.value
        val heights = st.floorY to st.ceilingY
        val heightsChanged = heightsDiffer(heights, lastPlanHeights)
        val wantAlign = (st.align == AlignState.SEARCHING || st.align == AlignState.UNCERTAIN) &&
            now - lastAlignAtMs > ALIGN_INTERVAL_MS
        if (version == lastPlanVersion && planeWalls.isEmpty() && !planDirty && !heightsChanged && !wantAlign) return
        planDirty = false
        lastPlanHeights = heights
        lastPlanAtMs = now
        lastPlanVersion = version
        val hints = planeWalls
        val rooms = sessionRooms
        val openings = sessionOpenings
        val ref = alignRef
        if (wantAlign) lastAlignAtMs = now
        planJob = viewModelScope.launch(Dispatchers.Default) {
            val snapshot = evidence.snapshot()
            val map = snapshot?.let { WallDensityExtractor.densityMap(it) }
            val peaks = edges.peaks()

            val builtRooms = rooms.map { sr ->
                // Gemessene Ecken + Unsicherheit: aus den Strahlen (aktuelle Höhen) oder gespeichert
                val (pts, sig) = when {
                    sr.rays != null -> {
                        val valid = sr.rays.filter { it.project(heights.first, heights.second) != null }
                        valid.map { it.project(heights.first, heights.second)!! } to
                            valid.map { it.sigmaM(heights.first, heights.second) ?: 0.15f }
                    }
                    sr.measured != null -> sr.measured to (sr.sigmas ?: List(sr.measured.size) { 0.15f })
                    else -> null to null
                }
                if (pts == null || sig == null) {
                    Room(sr.id, sr.name, sr.fixed.orEmpty())
                } else {
                    val poly = RoomPolygon.fromCorners(RoomSnapper.pruneCorners(pts, map))
                    val opt = RoomSnapper.optimize(poly, map, pts, sig, peaks)
                    Room(
                        sr.id, sr.name,
                        if (opt.size == 1) listOf(opt[0].a, opt[0].b) else opt.map { it.a },
                        userCorners = pts, cornerSigmas = sig,
                    )
                }
            }
            val roomWalls = builtRooms.flatMap { it.walls }
            val polys = builtRooms.filter { it.corners.size >= 3 }.map { it.corners }
            val auto = RoomSnapper.cleanAutoWalls(
                RoomSnapper.withoutDuplicates(FloorPlanBuilder.buildFromEvidence(snapshot, hints), roomWalls, rooms = polys),
                roomWalls,
                polys,
            )
            val allWalls = roomWalls + auto
            vision.maybeSweep(allWalls, heights.first)
            val manualOpenings = openings.mapNotNull { so ->
                val ends = so.fixed ?: run {
                    val r0 = so.rays?.getOrNull(0)
                    val r1 = so.rays?.getOrNull(1)
                    // Zuerst dort, wo der Blick die Wand trifft; nur ohne Wand der Boden-Schnitt
                    val pa = r0?.let { OpeningDetector.hitWall(it, allWalls) ?: it.project(heights.first, heights.second) }
                    val pb = r1?.let { OpeningDetector.hitWall(it, allWalls) ?: it.project(heights.first, heights.second) }
                    if (pa == null || pb == null) null else OpeningDetector.snapToWall(pa, pb, allWalls)
                }
                ends?.let { Opening(so.id, so.type, it.first, it.second, auto = false) }
            }
            val allOpenings = OpeningDetector.withoutSuppressed(
                OpeningDetector.merge(manualOpenings, OpeningDetector.detect(allWalls, snapshot)),
                suppressed,
            ).filter { OpeningDetector.isPlausible(it, allWalls) }

            val alignResults = if (wantAlign && ref != null && snapshot != null) {
                AlignmentSolver.solve(ref, AlignmentSolver.strongPoints(snapshot))
            } else {
                null
            }

            withContext(Dispatchers.Main) {
                _state.update {
                    if (sessionRooms == rooms && sessionOpenings == openings) {
                        it.copy(rooms = builtRooms, walls = auto, openings = allOpenings, edgePeaks = peaks)
                    } else {
                        it.copy(walls = auto, edgePeaks = peaks)
                    }
                }
                alignResults?.let { onAlignResults(it) }
                dirtySinceSave = true
                maybeAutosave()
            }
        }
    }

    // ---------- Ausrichtung (Weiterscannen) ----------

    private fun onAlignResults(results: List<AlignResult>) {
        val a = _state.value.align
        if (a == AlignState.ALIGNED || a == AlignState.NOT_NEEDED) return
        alignCandidates = results.filter { it.inlierShare >= 0.3f }
        alignCandidateIdx = 0
        if (AlignmentSolver.isConfident(results)) {
            applyAlignment(results.first().transform)
        } else if (alignCandidates.isNotEmpty()) {
            showCandidate()
        }
    }

    private fun showCandidate() {
        val c = alignCandidates.getOrNull(alignCandidateIdx) ?: return
        val inv = c.transform.inverse()
        val floor = project.floors[floorIndex]
        val preview = floor.rooms.flatMap { it.walls }.map { inv.apply(it) } + floor.autoWalls.map { inv.apply(it) }
        _state.update { it.copy(align = AlignState.UNCERTAIN, alignShare = c.inlierShare, alignPreview = preview) }
    }

    fun nextAlignCandidate() {
        if (alignCandidates.isEmpty()) return
        alignCandidateIdx = (alignCandidateIdx + 1) % alignCandidates.size
        showCandidate()
    }

    fun acceptAlignCandidate() {
        alignCandidates.getOrNull(alignCandidateIdx)?.let { applyAlignment(it.transform) }
    }

    /** Lädt die gespeicherte Etage in die laufende Sitzung (Etagen- -> Sitzungs-Koordinaten). */
    private fun applyAlignment(t: Transform2) {
        alignT = t
        val inv = t.inverse()
        val floor = project.floors[floorIndex]
        evidence.importCells(floor.evidence, inv)
        sessionRooms = floor.rooms.map {
            if (it.userCorners.isNotEmpty()) {
                SessionRoom(it.id, it.name, measured = it.userCorners.map(inv::apply), sigmas = it.cornerSigmas)
            } else {
                SessionRoom(it.id, it.name, fixed = it.corners.map(inv::apply))
            }
        } + sessionRooms
        sessionOpenings = floor.openings.filter { !it.auto }
            .map { SessionOpening(it.id, it.type, fixed = inv.apply(it.a) to inv.apply(it.b)) } + sessionOpenings
        suppressed = floor.suppressedOpenings.map(inv::apply) + suppressed
        _state.update {
            it.copy(
                align = AlignState.ALIGNED,
                alignPreview = emptyList(),
                samples = floor.samples.map { s -> s.copy(pos = inv.apply(s.pos)) } + it.samples,
                path = floor.path.map(inv::apply) + it.path,
                pendingCeilingHeight = floor.ceilingHeightM?.takeIf { it >= MIN_TRUSTED_CEILING_M },
                hint = "Ausgerichtet – gespeicherter Plan geladen, du kannst weiterscannen.",
            )
        }
        replan()
    }

    fun ceilingHeightConsumed() {
        _state.update { it.copy(pendingCeilingHeight = null) }
    }

    // ---------- Ecken, Türen, Fenster ----------

    fun setTool(t: Tool) {
        pendingOpeningRay = null
        _state.update { it.copy(tool = t, pendingOpening = null) }
    }

    /** Ergebnis von „Setzen“: Sichtstrahl durch das Fadenkreuz. */
    fun onAimed(ray: CornerRay?) {
        if (ray == null) return
        val tool = _state.value.tool
        when (tool) {
            Tool.FLOOR_CORNER, Tool.CEILING_CORNER -> _state.update {
                val rays = it.cornerRays + ray
                it.copy(cornerRays = rays, corners = projectRays(rays, it.floorY, it.ceilingY))
            }
            Tool.DOOR, Tool.WINDOW -> {
                val first = pendingOpeningRay
                if (first == null) {
                    pendingOpeningRay = ray
                    _state.update {
                        it.copy(
                            pendingOpening = ray.project(it.floorY, it.ceilingY),
                            hint = "Jetzt die andere Kante anpeilen und erneut setzen.",
                        )
                    }
                } else {
                    pendingOpeningRay = null
                    val type = if (tool == Tool.DOOR) OpeningType.DOOR else OpeningType.WINDOW
                    sessionOpenings = sessionOpenings + SessionOpening(ProjectStore.newId(), type, rays = listOf(first, ray))
                    _state.update { it.copy(pendingOpening = null, hint = "${tool.label} gesetzt.") }
                    replan()
                }
            }
        }
    }

    fun undo() {
        if (pendingOpeningRay != null) {
            pendingOpeningRay = null
            _state.update { it.copy(pendingOpening = null) }
            return
        }
        _state.update {
            val rays = it.cornerRays.dropLast(1)
            it.copy(cornerRays = rays, corners = projectRays(rays, it.floorY, it.ceilingY))
        }
    }

    /** 2 Ecken ergeben eine Wand, ab 3 Ecken einen geschlossenen Raum. */
    fun closeRoom() {
        val st = _state.value
        if (st.cornerRays.size < 2) return
        if (RoomPolygon.fromCorners(st.corners).isEmpty()) {
            _state.update { it.copy(hint = "Wände zu kurz (unter 0,5 m) – Ecken weiter auseinander setzen.") }
            return
        }
        val name = "Raum ${sessionRooms.size + 1}"
        sessionRooms = sessionRooms + SessionRoom(ProjectStore.newId(), name, rays = st.cornerRays)
        _state.update {
            it.copy(cornerRays = emptyList(), corners = emptyList(), hint = "$name übernommen – wird an die Scandaten angepasst.")
        }
        replan()
    }

    fun renameRoom(id: String, name: String) {
        if (name.isBlank()) return
        sessionRooms = sessionRooms.map { if (it.id == id) it.copy(name = name) else it }
        _state.update { s -> s.copy(rooms = s.rooms.map { if (it.id == id) it.copy(name = name) else it }) }
        replan()
    }

    fun deleteRoom(id: String) {
        sessionRooms = sessionRooms.filterNot { it.id == id }
        _state.update { s -> s.copy(rooms = s.rooms.filterNot { it.id == id }) }
        replan()
    }

    fun deleteOpening(id: String) {
        _state.value.openings.firstOrNull { it.id == id && it.auto }?.let { o ->
            suppressed = suppressed + Vec2((o.a.x + o.b.x) / 2, (o.a.y + o.b.y) / 2)
        }
        sessionOpenings = sessionOpenings.filterNot { it.id == id }
        _state.update { s -> s.copy(openings = s.openings.filterNot { it.id == id }) }
        replan()
    }

    fun setHint(message: String?) {
        _state.update { it.copy(hint = message) }
    }

    fun setArError(message: String?) {
        _state.update { it.copy(arError = message) }
    }

    private fun replan() {
        planDirty = true
        lastPlanAtMs = 0L
        dirtySinceSave = true
    }

    // ---------- Projekte & Etagen ----------

    fun projects(): List<ProjectStore.Summary> = store.list()

    val currentProject: Project get() = project

    fun newProject(name: String) {
        saveNow()
        project = ProjectStore.newProject(name.ifBlank { "Neues Projekt" })
        store.save(project)
        store.setLastOpened(project.id)
        startFloor(0)
    }

    fun openProject(id: String) {
        if (id == project.id) return
        saveNow()
        project = store.load(id) ?: return
        store.setLastOpened(id)
        startFloor(0)
    }

    fun renameProject(name: String) {
        if (name.isBlank()) return
        project = project.copy(name = name)
        _state.update { it.copy(projectName = name) }
        saveNow()
    }

    fun deleteProject(id: String) {
        store.delete(id)
        if (id == project.id) {
            project = store.list().firstOrNull()?.let { store.load(it.id) }
                ?: ProjectStore.newProject("Mein Zuhause").also { store.save(it) }
            store.setLastOpened(project.id)
            startFloor(0)
        }
    }

    fun addFloor(name: String) {
        saveNow()
        val floorName = name.ifBlank { "Etage ${project.floors.size + 1}" }
        project = project.copy(floors = project.floors + Floor(ProjectStore.newId(), floorName))
        store.save(project)
        startFloor(project.floors.size - 1)
    }

    fun switchFloor(index: Int) {
        if (index == floorIndex || index !in project.floors.indices) return
        saveNow()
        startFloor(index)
    }

    fun renameFloor(name: String) {
        if (name.isBlank()) return
        project = project.copy(floors = project.floors.mapIndexed { i, f -> if (i == floorIndex) f.copy(name = name) else f })
        _state.update { it.copy(floorNames = project.floors.map { f -> f.name }) }
        saveNow()
    }

    fun deleteFloor() {
        if (project.floors.size <= 1) return
        project = project.copy(floors = project.floors.filterIndexed { i, _ -> i != floorIndex })
        store.save(project)
        startFloor(0)
    }

    /** Gespeicherte Etage nicht ausrichten, sondern als neue, leere Etage weiterscannen. */
    fun skipAlignmentAsNewFloor() {
        addFloor("${project.floors[floorIndex].name} (neu)")
    }

    /** Neue Sitzung für eine Etage; ist sie nicht leer, muss die Sitzung erst ausgerichtet werden. */
    private fun startFloor(index: Int) {
        floorIndex = index
        evidence.clear()
        vision.clear()
        sessionRooms = emptyList()
        sessionOpenings = emptyList()
        pendingOpeningRay = null
        suppressed = emptyList()
        alignCandidates = emptyList()
        val floor = project.floors[index]
        val needsAlign = !floor.isEmpty
        alignT = Transform2.IDENTITY
        alignRef = if (needsAlign) AlignmentSolver.strongPoints(floor.evidence) else null
        lastAlignAtMs = 0L
        _state.value = ScanUiState(
            projectName = project.name,
            floorNames = project.floors.map { it.name },
            floorIndex = index,
            align = if (needsAlign) AlignState.SEARCHING else AlignState.NOT_NEEDED,
            pendingCeilingHeight = floor.ceilingHeightM?.takeIf { it >= MIN_TRUSTED_CEILING_M },
            hint = if (needsAlign) {
                "Gespeicherter Plan: einen bereits gescannten Bereich filmen, dann richtet sich die Sitzung automatisch aus."
            } else {
                null
            },
            lastSavedMs = project.updatedAtMs,
        )
        replan()
        dirtySinceSave = false
    }

    // ---------- Speichern ----------

    private fun maybeAutosave() {
        val now = System.currentTimeMillis()
        if (dirtySinceSave && now - lastSaveAtMs > AUTOSAVE_MS) saveNow()
    }

    /** Überträgt die Sitzung in Etagen-Koordinaten und speichert das Projekt. */
    fun saveNow() {
        lastSaveAtMs = System.currentTimeMillis()
        val st = _state.value
        val canMerge = st.align == AlignState.NOT_NEEDED || st.align == AlignState.ALIGNED
        if (canMerge) {
            val t = alignT
            val old = project.floors[floorIndex]
            val ceilingHeight = if (st.floorY != null && st.ceilingY != null) st.ceilingY - st.floorY else old.ceilingHeightM
            val floor = old.copy(
                rooms = st.rooms.map { r -> r.copy(corners = r.corners.map(t::apply), userCorners = r.userCorners.map(t::apply)) },
                openings = st.openings.map { o -> o.copy(a = t.apply(o.a), b = t.apply(o.b)) },
                autoWalls = st.walls.map(t::apply),
                samples = st.samples.map { s -> s.copy(pos = t.apply(s.pos)) },
                path = st.path.map(t::apply),
                evidenceCellM = evidence.cellM,
                evidence = evidence.exportCells(t),
                suppressedOpenings = suppressed.map(t::apply),
                ceilingHeightM = ceilingHeight,
            )
            project = project.copy(
                updatedAtMs = System.currentTimeMillis(),
                floors = project.floors.mapIndexed { i, f -> if (i == floorIndex) floor else f },
            )
        }
        runCatching { store.save(project) }
        dirtySinceSave = false
        _state.update { it.copy(lastSavedMs = project.updatedAtMs) }
    }

    // ---------- Export ----------

    fun export(format: ExportFormat, withHeatmap: Boolean): File {
        saveNow()
        return PlanExporter.export(getApplication(), project, project.floors[floorIndex], format, withHeatmap)
    }

    /** Rohdaten der aktuellen Sitzung (zur Fehlersuche und Abstimmung). */
    fun exportRawScan(): File {
        val s = _state.value
        val export = ScanExport(
            ssid = s.ssid,
            createdAtMs = System.currentTimeMillis(),
            samples = s.samples,
            walls = s.walls,
            manualWalls = s.manualWalls,
            manualRooms = s.rooms.map { it.corners },
            manualRoomRays = sessionRooms.mapNotNull { it.rays },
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
                floorDetected = s.floorDetected,
            ),
            openings = s.openings,
            rooms = s.rooms,
        )
        val app = getApplication<Application>()
        val dir = File(app.getExternalFilesDir(null) ?: app.filesDir, "scans").apply { mkdirs() }
        return File(dir, "scan-${export.createdAtMs}.json").also {
            it.writeText(json.encodeToString(ScanExport.serializer(), export))
        }
    }

    // ---------- Hilfen ----------

    private fun projectRays(rays: List<CornerRay>, floorY: Float?, ceilingY: Float?): List<Vec2> =
        rays.mapNotNull { it.project(floorY, ceilingY) }

    private fun heightsDiffer(a: Pair<Float?, Float?>, b: Pair<Float?, Float?>): Boolean {
        fun d(x: Float?, y: Float?) = (x == null) != (y == null) || (x != null && y != null && kotlin.math.abs(x - y) > 0.01f)
        return d(a.first, b.first) || d(a.second, b.second)
    }

    override fun onCleared() {
        saveNow()
        wifi.close()
        vision.close()
    }

    private companion object {
        const val WIFI_INTERVAL_MS = 1000L
        const val UI_INTERVAL_MS = 100L
        const val PLAN_INTERVAL_MS = 1500L
        const val ALIGN_INTERVAL_MS = 4000L
        const val AUTOSAVE_MS = 10_000L

        // Ältere Versionen haben die Decke oft ~0,5 m zu niedrig gemessen; solche Werte nicht wieder laden.
        const val MIN_TRUSTED_CEILING_M = 2.1f
    }
}
