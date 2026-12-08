package app.wlanheatmap.model

import app.wlanheatmap.plan.EvidenceCell
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Ein Gebäude-Projekt mit einer oder mehreren Etagen. Alle Koordinaten in Metern. */
@Serializable
data class Project(
    val id: String,
    val name: String,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val floors: List<Floor>,
)

/**
 * Eine Etage im eigenen, festen Koordinatensystem ("Etagen-Koordinaten").
 * Jede Scan-Sitzung wird beim Weiterscannen per [Transform2] darauf ausgerichtet.
 */
@Serializable
data class Floor(
    val id: String,
    val name: String,
    val rooms: List<Room> = emptyList(),
    val openings: List<Opening> = emptyList(),
    /** Automatisch erkannte Wände außerhalb der gesetzten Räume. */
    val autoWalls: List<Wall> = emptyList(),
    val samples: List<WifiSample> = emptyList(),
    val path: List<Vec2> = emptyList(),
    val evidenceCellM: Float = 0.05f,
    val evidence: List<EvidenceCell> = emptyList(),
    /** Stellen, an denen der Nutzer automatisch erkannte Öffnungen gelöscht hat. */
    val suppressedOpenings: List<Vec2> = emptyList(),
    /** Deckenhöhe über dem Boden, falls bekannt. */
    val ceilingHeightM: Float? = null,
) {
    val isEmpty get() = rooms.isEmpty() && autoWalls.isEmpty() && evidence.isEmpty() && samples.isEmpty()
}

/** Raum als geschlossenes Polygon (Ecken in Etagen-Koordinaten, gegen den Uhrzeigersinn egal). */
@Serializable
data class Room(
    val id: String,
    val name: String,
    val corners: List<Vec2>,
    /** Gemessene (angepeilte) Ecken und ihre Unsicherheit – Grundlage für die Neuberechnung mit mehr Daten. */
    val userCorners: List<Vec2> = emptyList(),
    val cornerSigmas: List<Float> = emptyList(),
) {
    val walls: List<Wall> get() = PlanMath.closedWalls(corners)
    val areaM2: Float get() = PlanMath.area(corners)
    val centroid: Vec2 get() = PlanMath.centroid(corners)
}

@Serializable
enum class OpeningType { DOOR, WINDOW }

/** Tür oder Fenster als Strecke auf einer Wand. */
@Serializable
data class Opening(
    val id: String,
    val type: OpeningType,
    val a: Vec2,
    val b: Vec2,
    /** true = automatisch erkannt, false = von Hand gesetzt. */
    val auto: Boolean = false,
) {
    val widthM: Float get() = hypot(b.x - a.x, b.y - a.y)
}

/** Starre 2D-Transformation (Drehung um den Ursprung, dann Verschiebung). */
@Serializable
data class Transform2(val angleRad: Float = 0f, val tx: Float = 0f, val tz: Float = 0f) {
    fun apply(p: Vec2): Vec2 {
        val c = cos(angleRad)
        val s = sin(angleRad)
        return Vec2(c * p.x - s * p.y + tx, s * p.x + c * p.y + tz)
    }

    fun apply(w: Wall) = Wall(apply(w.a), apply(w.b))

    fun inverse(): Transform2 {
        val c = cos(-angleRad)
        val s = sin(-angleRad)
        return Transform2(-angleRad, -(c * tx - s * tz), -(s * tx + c * tz))
    }

    val isIdentity get() = abs(angleRad) < 1e-6f && abs(tx) < 1e-6f && abs(tz) < 1e-6f

    companion object {
        val IDENTITY = Transform2()
    }
}

object PlanMath {
    fun closedWalls(c: List<Vec2>): List<Wall> =
        if (c.size < 2) emptyList() else if (c.size == 2) listOf(Wall(c[0], c[1])) else List(c.size) { Wall(c[it], c[(it + 1) % c.size]) }

    /** Fläche nach der Gaußschen Trapezformel; 0 für weniger als 3 Ecken. */
    fun area(c: List<Vec2>): Float {
        if (c.size < 3) return 0f
        var s = 0.0
        for (i in c.indices) {
            val a = c[i]
            val b = c[(i + 1) % c.size]
            s += a.x.toDouble() * b.y - b.x.toDouble() * a.y
        }
        return (abs(s) / 2).toFloat()
    }

    fun centroid(c: List<Vec2>): Vec2 {
        if (c.isEmpty()) return Vec2(0f, 0f)
        if (c.size < 3) return Vec2(c.map { it.x }.average().toFloat(), c.map { it.y }.average().toFloat())
        var a = 0.0
        var cx = 0.0
        var cy = 0.0
        for (i in c.indices) {
            val p = c[i]
            val q = c[(i + 1) % c.size]
            val cross = p.x.toDouble() * q.y - q.x.toDouble() * p.y
            a += cross
            cx += (p.x + q.x) * cross
            cy += (p.y + q.y) * cross
        }
        if (abs(a) < 1e-9) return Vec2(c.map { it.x }.average().toFloat(), c.map { it.y }.average().toFloat())
        return Vec2((cx / (3 * a)).toFloat(), (cy / (3 * a)).toFloat())
    }

    fun length(w: Wall) = hypot(w.b.x - w.a.x, w.b.y - w.a.y)

    fun distToSegment(p: Vec2, s: Wall): Float {
        val abx = s.b.x - s.a.x
        val aby = s.b.y - s.a.y
        val l2 = abx * abx + aby * aby
        if (l2 < 1e-9f) return hypot(p.x - s.a.x, p.y - s.a.y)
        val t = (((p.x - s.a.x) * abx + (p.y - s.a.y) * aby) / l2).coerceIn(0f, 1f)
        return hypot(p.x - (s.a.x + t * abx), p.y - (s.a.y + t * aby))
    }

    /** Projektion eines Punkts auf die Strecke. */
    fun projectOnto(p: Vec2, s: Wall): Vec2 {
        val abx = s.b.x - s.a.x
        val aby = s.b.y - s.a.y
        val l2 = abx * abx + aby * aby
        if (l2 < 1e-9f) return s.a
        val t = (((p.x - s.a.x) * abx + (p.y - s.a.y) * aby) / l2).coerceIn(0f, 1f)
        return Vec2(s.a.x + t * abx, s.a.y + t * aby)
    }

    /** Formatierte Länge, z. B. "3,42 m". */
    fun meters(v: Float) = "%.2f m".format(v).replace('.', ',')

    fun squareMeters(v: Float) = "%.1f m²".format(v).replace('.', ',')
}
