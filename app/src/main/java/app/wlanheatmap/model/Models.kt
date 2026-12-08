package app.wlanheatmap.model

import app.wlanheatmap.plan.EvidenceCell
import kotlinx.serialization.Serializable

/** Punkt auf dem Grundriss in Metern (Draufsicht: x = ARCore-X, y = ARCore-Z). */
@Serializable
data class Vec2(val x: Float, val y: Float)

/** Eine WLAN-Messung an einer Position. */
@Serializable
data class WifiSample(
    val pos: Vec2,
    val rssiDbm: Int,
    val linkSpeedMbps: Int,
)

/** Wand als Strecke im Grundriss. */
@Serializable
data class Wall(val a: Vec2, val b: Vec2)

/** Exportformat eines kompletten Scans. */
@Serializable
data class ScanExport(
    val ssid: String?,
    val createdAtMs: Long,
    val samples: List<WifiSample>,
    val walls: List<Wall>,
    val manualWalls: List<Wall> = emptyList(),
    /** Rohe Wandbeweise (Treffer/freier Raum je Zelle) zum Nachrechnen und Abstimmen. */
    val evidenceCellM: Float? = null,
    val evidence: List<EvidenceCell> = emptyList(),
    /** Ursprünglich gesetzte Ecken je Raum. */
    val manualRooms: List<List<Vec2>> = emptyList(),
    /** Laufweg (alle 20 cm ein Punkt) – zeigt Drift und abgedeckte Bereiche. */
    val path: List<Vec2> = emptyList(),
    val diagnostics: ScanDiagnostics? = null,
)

@Serializable
data class ScanDiagnostics(
    val appBuild: Int,
    val androidSdk: Int,
    val device: String,
    val floorY: Float?,
    val ceilingY: Float?,
    val depthActive: Boolean,
    val nnActive: Boolean,
    val wifiProblem: String?,
    val wifiReadsOk: Int,
    val wifiReadsFailed: Int,
)
