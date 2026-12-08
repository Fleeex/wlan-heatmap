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

/**
 * Angepeilte Ecke als Sichtstrahl (Kameraposition + Richtung). Die Position auf dem Grundriss wird
 * erst beim Auswerten mit der dann bekannten Boden- bzw. Deckenhöhe berechnet – so werden Ecken
 * automatisch korrigiert, wenn ARCore den Boden später genauer erkennt oder die Deckenhöhe nachträglich gesetzt wird.
 */
@Serializable
data class CornerRay(
    val ox: Float, val oy: Float, val oz: Float,
    val dx: Float, val dy: Float, val dz: Float,
    val ceiling: Boolean,
) {
    fun project(floorY: Float?, ceilingY: Float?): Vec2? {
        val planeY = (if (ceiling) ceilingY else floorY) ?: return null
        if (kotlin.math.abs(dy) < 1e-4f) return null
        val t = (planeY - oy) / dy
        if (t < 0.2f || t > 15f) return null
        return Vec2(ox + t * dx, oz + t * dz)
    }

    /**
     * Unsicherheit (1σ, Meter) der angepeilten Position auf dem Grundriss: Zielfehler ≈ 1,2° wird mit
     * Entfernung / Steilheit des Blicks vergrößert, dazu der Fehler der Boden- bzw. Deckenhöhe.
     */
    fun sigmaM(floorY: Float?, ceilingY: Float?): Float? {
        val planeY = (if (ceiling) ceilingY else floorY) ?: return null
        if (kotlin.math.abs(dy) < 1e-4f) return null
        val t = (planeY - oy) / dy
        if (t < 0.2f || t > 15f) return null
        val horiz = t * kotlin.math.hypot(dx, dz)
        val vert = kotlin.math.abs(planeY - oy)
        val aim = t * AIM_ERROR_RAD / kotlin.math.max(kotlin.math.abs(dy), 0.1f)
        val heightErr = (if (ceiling) 0.06f else 0.03f) * horiz / kotlin.math.max(vert, 0.2f)
        return kotlin.math.sqrt(aim * aim + heightErr * heightErr + 0.03f * 0.03f).coerceIn(0.05f, 1f)
    }

    private companion object {
        const val AIM_ERROR_RAD = 0.02f
    }
}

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
    /** Sichtstrahlen der gesetzten Ecken je Raum. */
    val manualRoomRays: List<List<CornerRay>> = emptyList(),
    /** Laufweg (alle 20 cm ein Punkt) – zeigt Drift und abgedeckte Bereiche. */
    val path: List<Vec2> = emptyList(),
    val diagnostics: ScanDiagnostics? = null,
    val openings: List<Opening> = emptyList(),
    val rooms: List<Room> = emptyList(),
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
    val floorDetected: Boolean = false,
)
