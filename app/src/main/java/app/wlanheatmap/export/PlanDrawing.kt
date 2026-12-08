package app.wlanheatmap.export

import app.wlanheatmap.model.Floor
import app.wlanheatmap.model.OpeningType
import app.wlanheatmap.model.PlanMath
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class Layer(val dxfName: String, val dxfColor: Int) {
    WALL("WAENDE", 7),
    AUTO_WALL("WAENDE_AUTO", 8),
    DOOR("TUEREN", 3),
    WINDOW("FENSTER", 5),
    DIMENSION("MASSE", 1),
    LABEL("RAEUME", 2),
}

data class DLine(val a: Vec2, val b: Vec2, val layer: Layer, val widthM: Float)

/** Text, [pos] = Mittelpunkt; [angleDeg] gegen den Uhrzeigersinn in Plan-Koordinaten (z nach unten). */
data class DText(val pos: Vec2, val text: String, val sizeM: Float, val layer: Layer, val angleDeg: Float = 0f)

/** Maßstabsunabhängige Zeichnung eines Etagenplans in Metern (x nach rechts, z nach unten). */
class PlanDrawing(val lines: List<DLine>, val texts: List<DText>) {
    val minX = (lines.flatMap { listOf(it.a.x, it.b.x) } + texts.map { it.pos.x }).minOrNull() ?: 0f
    val maxX = (lines.flatMap { listOf(it.a.x, it.b.x) } + texts.map { it.pos.x }).maxOrNull() ?: 1f
    val minZ = (lines.flatMap { listOf(it.a.y, it.b.y) } + texts.map { it.pos.y }).minOrNull() ?: 0f
    val maxZ = (lines.flatMap { listOf(it.a.y, it.b.y) } + texts.map { it.pos.y }).maxOrNull() ?: 1f
    val width get() = max(0.5f, maxX - minX)
    val height get() = max(0.5f, maxZ - minZ)
    val isEmpty get() = lines.isEmpty()
}

object PlanDrawingBuilder {
    private const val WALL_W = 0.12f
    private const val AUTO_W = 0.06f
    private const val TEXT_M = 0.18f
    private const val DIM_TEXT_M = 0.13f

    fun build(floor: Floor, showDimensions: Boolean = true): PlanDrawing {
        val lines = ArrayList<DLine>()
        val texts = ArrayList<DText>()
        for (room in floor.rooms) {
            val walls = room.walls
            walls.forEach { lines += DLine(it.a, it.b, Layer.WALL, WALL_W) }
            if (showDimensions) {
                val c = room.centroid
                walls.forEach { w -> dimension(w, c)?.let { texts += it } }
            }
            val area = room.areaM2
            val label = if (area > 0f) "${room.name}\n${PlanMath.squareMeters(area)}" else room.name
            texts += DText(room.centroid, label, TEXT_M, Layer.LABEL)
        }
        floor.autoWalls.forEach { lines += DLine(it.a, it.b, Layer.AUTO_WALL, AUTO_W) }
        for (o in floor.openings) {
            when (o.type) {
                OpeningType.DOOR -> door(o.a, o.b, lines)
                OpeningType.WINDOW -> window(o.a, o.b, lines)
            }
            if (showDimensions) {
                val mid = Vec2((o.a.x + o.b.x) / 2, (o.a.y + o.b.y) / 2)
                texts += DText(mid, PlanMath.meters(o.widthM), DIM_TEXT_M * 0.8f, Layer.DIMENSION, readableAngle(o.a, o.b))
            }
        }
        return PlanDrawing(lines, texts)
    }

    /** Wandlänge als Text, etwas nach innen (zum Raumschwerpunkt) versetzt. */
    private fun dimension(w: Wall, inside: Vec2): DText? {
        val len = PlanMath.length(w)
        if (len < 0.3f) return null
        val mx = (w.a.x + w.b.x) / 2
        val mz = (w.a.y + w.b.y) / 2
        var nx = -(w.b.y - w.a.y) / len
        var nz = (w.b.x - w.a.x) / len
        if ((inside.x - mx) * nx + (inside.y - mz) * nz < 0) {
            nx = -nx
            nz = -nz
        }
        return DText(Vec2(mx + nx * 0.25f, mz + nz * 0.25f), PlanMath.meters(len), DIM_TEXT_M, Layer.DIMENSION, readableAngle(w.a, w.b))
    }

    /** Türblatt (Linie) und Schwenkbogen als Polylinie; Anschlag an [a]. */
    private fun door(a: Vec2, b: Vec2, out: MutableList<DLine>) {
        val r = hypot(b.x - a.x, b.y - a.y)
        if (r < 0.1f) return
        val base = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
        val open = base - PI / 2
        val leafEnd = Vec2(a.x + (r * cos(open)).toFloat(), a.y + (r * sin(open)).toFloat())
        out += DLine(a, b, Layer.DOOR, 0.02f)
        out += DLine(a, leafEnd, Layer.DOOR, 0.03f)
        val steps = 12
        var prev = leafEnd
        for (k in 1..steps) {
            val ang = open + (base - open) * k / steps
            val p = Vec2(a.x + (r * cos(ang)).toFloat(), a.y + (r * sin(ang)).toFloat())
            out += DLine(prev, p, Layer.DOOR, 0.01f)
            prev = p
        }
    }

    /** Fenster als drei parallele Linien in der Wand. */
    private fun window(a: Vec2, b: Vec2, out: MutableList<DLine>) {
        val len = hypot(b.x - a.x, b.y - a.y)
        if (len < 0.1f) return
        val nx = -(b.y - a.y) / len
        val nz = (b.x - a.x) / len
        for (off in listOf(-0.05f, 0f, 0.05f)) {
            out += DLine(Vec2(a.x + nx * off, a.y + nz * off), Vec2(b.x + nx * off, b.y + nz * off), Layer.WINDOW, 0.015f)
        }
        out += DLine(Vec2(a.x - nx * 0.06f, a.y - nz * 0.06f), Vec2(a.x + nx * 0.06f, a.y + nz * 0.06f), Layer.WINDOW, 0.015f)
        out += DLine(Vec2(b.x - nx * 0.06f, b.y - nz * 0.06f), Vec2(b.x + nx * 0.06f, b.y + nz * 0.06f), Layer.WINDOW, 0.015f)
    }

    /** Winkel entlang a→b, so gedreht, dass Text nie auf dem Kopf steht. */
    fun readableAngle(a: Vec2, b: Vec2): Float {
        var deg = Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat()
        if (deg > 90f) deg -= 180f
        if (deg < -90f) deg += 180f
        return min(90f, max(-90f, deg))
    }
}
