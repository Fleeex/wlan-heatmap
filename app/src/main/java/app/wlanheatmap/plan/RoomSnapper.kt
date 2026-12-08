package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/**
 * Passt einen aus Ecken gebauten Raum an die Scandaten an:
 *  1. Der ganze Raum darf sich um ±5° drehen (alle Wände gemeinsam, damit die rechten Winkel bleiben).
 *  2. Jede Wand darf sich um ±30 cm quer verschieben, hin zur höchsten Wanddichte.
 *  3. Verschoben wird nur, wenn dort ein deutlicher Kamm ist (dichter als 25 cm daneben und über der Wandschwelle).
 *  4. Die Ecken werden als Schnittpunkte benachbarter Wände neu berechnet – der Raum bleibt geschlossen.
 * Ausgangspunkt sind immer die ursprünglichen Ecken; wiederholtes Anpassen schaukelt sich nicht auf.
 */
object RoomSnapper {
    private const val MAX_ROT_DEG = 5.0
    private const val ROT_STEP_DEG = 0.5
    private const val MAX_SHIFT_M = 0.30f
    private const val SHIFT_STEP_M = 0.025f
    private const val RIDGE_RATIO = 1.8f
    private const val SIDE_M = 0.25f
    private const val PRUNE_MAX_M = 0.8f
    // Abgestimmt am 2. echten Scan: falsche Ecke hatte eine Wand ohne Kamm (0) bei direktem Kamm 3335,
    // echte Ecken hatten über beide Wände ≥ 2676 bei direktem Kamm ≤ 845.
    private const val PRUNE_RATIO = 0.6f
    private const val INSIDE_MARGIN_M = 0.3f
    private const val BEHIND_MAX_M = 1.5f
    private const val OFF_AXIS_DEG = 12.0
    private const val OFF_AXIS_MAX_LEN_M = 3f
    private const val TRIM_M = 0.15f
    private const val K_DATA = 4f
    private const val K_CORNER = 2f
    private const val SUPPORT_D0 = 8f
    private const val ROT_SIGMA_DEG = 3.0
    private const val MIN_SIGMA_M = 0.04f
    private const val DEFAULT_SIGMA_M = 0.15f
    private const val MAX_RANGE_M = 1.0f // Wandenden nicht mitbewerten (Ecken sind unscharf)

    fun snap(walls: List<Wall>, map: DensityMap?): List<Wall> = optimize(walls, map, emptyList(), emptyList())

    /**
     * Raum als Abwägung zwischen gesetzten Ecken und Messdaten (Energie-Minimierung):
     *
     *   E = Σ_Wände [ −K · Stützung(o) + ½ (o / σ)² ]  +  ½ (θ / σθ)²
     *
     *  - o: Querverschiebung einer Wand, θ: gemeinsame Drehung (rechte Winkel bleiben erhalten)
     *  - σ: Unsicherheit der Ecken dieser Wand – aus Entfernung und Blickwinkel beim Anpeilen
     *    (nahe, steil angepeilte Ecken ≈ 5 cm, ferne, flach angepeilte bis 1 m)
     *  - Stützung = Kontrast/(Kontrast + D0): wie deutlich die Wanddichte dort einen Kamm bildet.
     *    Je mehr gemessen wurde, desto näher an 1 – die Messdaten gewinnen mit der Zeit an Gewicht.
     * Ausgangspunkt sind immer die gemessenen Ecken; das Ergebnis hängt nur von ihnen und den
     * gesammelten Daten ab und konvergiert, statt sich aufzuschaukeln.
     */
    fun optimize(
        walls: List<Wall>,
        map: DensityMap?,
        measured: List<Vec2>,
        sigmas: List<Float>,
        peaks: List<CornerPeak> = emptyList(),
    ): List<Wall> {
        if (map == null || walls.isEmpty()) return walls
        val closed = walls.size >= 3 && walls.indices.all { i ->
            dist(walls[i].b, walls[(i + 1) % walls.size].a) < 1e-3f
        }
        val wallSigma = FloatArray(walls.size) { i ->
            max(MIN_SIGMA_M, (sigmaNear(walls[i].a, measured, sigmas) + sigmaNear(walls[i].b, measured, sigmas)) / 2)
        }
        val cx = walls.map { (it.a.x + it.b.x) / 2 }.average().toFloat()
        val cz = walls.map { (it.a.y + it.b.y) / 2 }.average().toFloat()

        var bestRot = 0.0
        var bestEnergy = Float.MAX_VALUE
        var bestOffsets = FloatArray(walls.size)
        var rot = -MAX_ROT_DEG
        while (rot <= MAX_ROT_DEG + 1e-9) {
            val rotated = walls.map { rotate(it, cx, cz, Math.toRadians(rot)) }
            val offsets = FloatArray(walls.size)
            var energy = (0.5 * (rot / ROT_SIGMA_DEG) * (rot / ROT_SIGMA_DEG)).toFloat()
            rotated.forEachIndexed { i, w ->
                val (off, e) = bestEdge(w, map, wallSigma[i])
                offsets[i] = off
                energy += e
            }
            if (energy < bestEnergy - 1e-4f) {
                bestEnergy = energy
                bestRot = rot
                bestOffsets = offsets
            }
            rot += ROT_STEP_DEG
        }
        val rotated = walls.map { rotate(it, cx, cz, Math.toRadians(bestRot)) }

        // Ecken-Term (triangulierte senkrechte Kanten): koppelt benachbarte Wände, deshalb
        // Koordinatenabstieg – jede Wand wird mit festgehaltenen Nachbarn neu optimiert.
        if (closed && peaks.isNotEmpty()) {
            val n = rotated.size
            repeat(2) {
                for (i in 0 until n) {
                    val prev = shift(rotated[(i - 1 + n) % n], bestOffsets[(i - 1 + n) % n])
                    val next = shift(rotated[(i + 1) % n], bestOffsets[(i + 1) % n])
                    val range = (3 * wallSigma[i]).coerceIn(0.1f, MAX_RANGE_M)
                    var bo = bestOffsets[i]
                    var be = Float.MAX_VALUE
                    var off = -range
                    while (off <= range + 1e-6f) {
                        val w = shift(rotated[i], off)
                        var e = energyAt(rotated[i], map, wallSigma[i], off)
                        intersect(prev, w)?.let { e -= K_CORNER * EdgeEvidence.attraction(it, peaks) }
                        intersect(w, next)?.let { e -= K_CORNER * EdgeEvidence.attraction(it, peaks) }
                        if (e < be - 1e-5f) {
                            be = e
                            bo = off
                        }
                        off += SHIFT_STEP_M
                    }
                    bestOffsets[i] = bo
                }
            }
        }
        if (abs(bestRot) < 1e-9 && bestOffsets.all { it == 0f }) return walls

        val shifted = rotated.mapIndexed { i, w -> shift(w, bestOffsets[i]) }
        if (!closed) return shifted

        // Ecken neu als Schnittpunkte
        val n = shifted.size
        val corners = List(n) { i -> intersect(shifted[(i - 1 + n) % n], shifted[i]) ?: shifted[i].a }
        val result = List(n) { Wall(corners[it], corners[(it + 1) % n]) }
        return if (RoomPolygon.selfIntersects(corners)) walls else result
    }

    /** Beste Verschiebung einer Wand und ihre Energie (Datenterm + Prior der Ecken). */
    private fun bestEdge(w: Wall, map: DensityMap, sigma: Float): Pair<Float, Float> {
        val len = length(w)
        if (len < 2 * TRIM_M + 0.2f) return 0f to 0f
        val ux = (w.b.x - w.a.x) / len
        val uz = (w.b.y - w.a.y) / len
        val ax = w.a.x + ux * TRIM_M
        val az = w.a.y + uz * TRIM_M
        val bx = w.b.x - ux * TRIM_M
        val bz = w.b.y - uz * TRIM_M
        val range = (3 * sigma).coerceIn(0.1f, MAX_RANGE_M)
        var bestOff = 0f
        var bestE = Float.MAX_VALUE
        var off = -range
        while (off <= range + 1e-6f) {
            val e = dataEnergy(map, ax, az, bx, bz, off, sigma)
            if (e < bestE - 1e-5f || (abs(e - bestE) <= 1e-5f && abs(off) < abs(bestOff))) {
                bestE = e
                bestOff = off
            }
            off += SHIFT_STEP_M
        }
        return bestOff to bestE
    }

    private fun dataEnergy(map: DensityMap, ax: Float, az: Float, bx: Float, bz: Float, off: Float, sigma: Float): Float {
        val c = map.meanAlong(ax, az, bx, bz, off)
        val side = max(map.meanAlong(ax, az, bx, bz, off + SIDE_M), map.meanAlong(ax, az, bx, bz, off - SIDE_M))
        val contrast = max(0f, c - side)
        val support = contrast / (contrast + SUPPORT_D0)
        return -K_DATA * support + 0.5f * (off / sigma) * (off / sigma)
    }

    /** Energie einer Wand bei Verschiebung [off] (ohne Ecken-Term). */
    private fun energyAt(w: Wall, map: DensityMap, sigma: Float, off: Float): Float {
        val len = length(w)
        if (len < 2 * TRIM_M + 0.2f) return 0.5f * (off / sigma) * (off / sigma)
        val ux = (w.b.x - w.a.x) / len
        val uz = (w.b.y - w.a.y) / len
        return dataEnergy(map, w.a.x + ux * TRIM_M, w.a.y + uz * TRIM_M, w.b.x - ux * TRIM_M, w.b.y - uz * TRIM_M, off, sigma)
    }

    private fun sigmaNear(p: Vec2, measured: List<Vec2>, sigmas: List<Float>): Float {
        var best = DEFAULT_SIGMA_M
        var bestD = 0.8f
        for (i in measured.indices) {
            val d = dist(p, measured[i])
            if (d < bestD) {
                bestD = d
                best = sigmas.getOrElse(i) { DEFAULT_SIGMA_M }
            }
        }
        return best
    }

    /**
     * Entfernt Ecken, die der Scan widerlegt: Wenn die direkte Verbindung der beiden Nachbarecken
     * auf einem deutlichen Wandkamm liegt, eine der zwei Wände über die Ecke aber keinen vergleichbaren Kamm hat,
     * war die Ecke falsch gesetzt (z. B. angepeilt, bevor der Boden erkannt war).
     * Echte Vor- und Rücksprünge (L-Form, Nischen) haben selbst Wanddichte und bleiben erhalten.
     */
    fun pruneCorners(corners: List<Vec2>, map: DensityMap?): List<Vec2> {
        if (map == null) return corners
        val c = corners.toMutableList()
        var changed = true
        while (changed && c.size > 3) {
            changed = false
            for (i in c.indices) {
                val p = c[(i - 1 + c.size) % c.size]
                val q = c[(i + 1) % c.size]
                if (distToSegment(c[i], Wall(p, q)) > PRUNE_MAX_M) continue
                val skip = bestOffset(Wall(p, q), map).second
                if (skip <= 0f) continue
                // Schwächere der beiden Wände über die Ecke; ohne eigenen Kamm zählt sie als 0
                val viaCorner = minOf(bestOffset(Wall(p, c[i]), map).second, bestOffset(Wall(c[i], q), map).second)
                if (viaCorner < PRUNE_RATIO * skip) {
                    c.removeAt(i)
                    changed = true
                    break
                }
            }
        }
        return c
    }

    /** Beste Querverschiebung einer Wand; 0, wenn kein deutlicher Kamm in Reichweite ist. */
    private fun bestOffset(w: Wall, map: DensityMap): Pair<Float, Float> {
        val len = length(w)
        if (len < 2 * TRIM_M + 0.2f) return 0f to 0f
        val ux = (w.b.x - w.a.x) / len
        val uz = (w.b.y - w.a.y) / len
        val ax = w.a.x + ux * TRIM_M
        val az = w.a.y + uz * TRIM_M
        val bx = w.b.x - ux * TRIM_M
        val bz = w.b.y - uz * TRIM_M
        var bestOff = 0f
        var bestVal = -1f
        var off = -MAX_SHIFT_M
        while (off <= MAX_SHIFT_M + 1e-6f) {
            val v = map.meanAlong(ax, az, bx, bz, off)
            if (v > bestVal || (v == bestVal && abs(off) < abs(bestOff))) {
                bestVal = v
                bestOff = off
            }
            off += SHIFT_STEP_M
        }
        val sides = max(map.meanAlong(ax, az, bx, bz, bestOff + SIDE_M), map.meanAlong(ax, az, bx, bz, bestOff - SIDE_M))
        val ridge = bestVal >= map.threshold * 0.5f && bestVal >= RIDGE_RATIO * sides
        return if (ridge) bestOff to bestVal else 0f to 0f
    }

    private fun rotate(w: Wall, cx: Float, cz: Float, a: Double): Wall {
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        fun r(p: Vec2) = Vec2(cx + (p.x - cx) * c - (p.y - cz) * s, cz + (p.x - cx) * s + (p.y - cz) * c)
        return Wall(r(w.a), r(w.b))
    }

    /** Verschiebt quer zur Wand; positive Werte nach links (gleiche Konvention wie [DensityMap.meanAlong]). */
    private fun shift(w: Wall, off: Float): Wall {
        val len = length(w)
        if (len < 1e-3f || off == 0f) return w
        val nx = -(w.b.y - w.a.y) / len * off
        val nz = (w.b.x - w.a.x) / len * off
        return Wall(Vec2(w.a.x + nx, w.a.y + nz), Vec2(w.b.x + nx, w.b.y + nz))
    }

    private fun intersect(p: Wall, q: Wall): Vec2? {
        val dx1 = p.b.x - p.a.x
        val dz1 = p.b.y - p.a.y
        val dx2 = q.b.x - q.a.x
        val dz2 = q.b.y - q.a.y
        val cross = dx1 * dz2 - dz1 * dx2
        val l = length(p) * length(q)
        if (l < 1e-6f || abs(cross) / l < 0.3f) return null
        val t = ((q.a.x - p.a.x) * dz2 - (q.a.y - p.a.y) * dx2) / cross
        return Vec2(p.a.x + dx1 * t, p.a.y + dz1 * t)
    }

    /**
     * Entfernt automatische Wände, die auf einer manuellen Wand liegen (beide Enden höchstens [tolM] entfernt)
     * oder vollständig im Inneren eines gesetzten Raums (dort sind es Möbel – die Wände hat der Nutzer festgelegt).
     */
    fun withoutDuplicates(
        auto: List<Wall>,
        manual: List<Wall>,
        tolM: Float = 0.25f,
        rooms: List<List<Vec2>> = emptyList(),
    ): List<Wall> =
        if (manual.isEmpty()) auto else auto.filterNot { w ->
            val duplicate = manual.any { m -> distToSegment(w.a, m) <= tolM && distToSegment(w.b, m) <= tolM }
            val inside = rooms.any { room ->
                room.size >= 3 && inside(w.a, room) && inside(w.b, room) &&
                    manual.none { m -> distToSegment(w.a, m) <= INSIDE_MARGIN_M || distToSegment(w.b, m) <= INSIDE_MARGIN_M }
            }
            duplicate || inside
        }

    /**
     * Entfernt automatische Wände, die parallel hinter einer Raumwand und außerhalb aller Räume liegen.
     * Sie entstehen, wenn die Kamera durch Fensterglas misst (im 4. echten Scan 0,2–0,9 m hinter der Wand,
     * mit „Fenstern“ darauf).
     */
    fun withoutThroughWindowWalls(auto: List<Wall>, roomWalls: List<Wall>, rooms: List<List<Vec2>>): List<Wall> {
        if (roomWalls.isEmpty() || rooms.isEmpty()) return auto
        return auto.filterNot { w ->
            val mid = Vec2((w.a.x + w.b.x) / 2, (w.a.y + w.b.y) / 2)
            if (rooms.any { it.size >= 3 && inside(mid, it) }) return@filterNot false
            val lw = length(w)
            if (lw < 1e-3f) return@filterNot true
            roomWalls.any { m ->
                val lm = length(m)
                if (lm < 1e-3f) return@any false
                val ux = (m.b.x - m.a.x) / lm
                val uz = (m.b.y - m.a.y) / lm
                val sin = abs(ux * (w.b.y - w.a.y) / lw - uz * (w.b.x - w.a.x) / lw)
                if (sin > 0.17f) return@any false
                val perp = abs(-(mid.x - m.a.x) * uz + (mid.y - m.a.y) * ux)
                if (perp > BEHIND_MAX_M) return@any false
                val t0 = (w.a.x - m.a.x) * ux + (w.a.y - m.a.y) * uz
                val t1 = (w.b.x - m.a.x) * ux + (w.b.y - m.a.y) * uz
                val overlap = minOf(maxOf(t0, t1), lm) - maxOf(minOf(t0, t1), 0f)
                overlap >= 0.5f * lw
            }
        }
    }

    /**
     * Aufräumen der automatischen Wände, sobald gesetzte Räume existieren (abgestimmt am 4. echten Scan):
     *  - innerhalb eines gesetzten Raums gibt es keine Wände (dort sind es Möbel),
     *  - Wände hinter einer Raumwand (durch Glas gemessen) fallen weg,
     *  - kurze Stücke, die schräg zu den Achsen des Raums stehen, fallen weg. Lange 45°-Wände bleiben.
     */
    fun cleanAutoWalls(auto: List<Wall>, roomWalls: List<Wall>, rooms: List<List<Vec2>>): List<Wall> {
        val polys = rooms.filter { it.size >= 3 }
        if (roomWalls.isEmpty()) return auto
        val angles = roomWalls.map { kotlin.math.atan2((it.b.y - it.a.y).toDouble(), (it.b.x - it.a.x).toDouble()) }
        val theta0 = AngleSnap.dominant(angles.toDoubleArray(), DoubleArray(roomWalls.size) { length(roomWalls[it]).toDouble() })
        val kept = auto.filterNot { w ->
            val mid = Vec2((w.a.x + w.b.x) / 2, (w.a.y + w.b.y) / 2)
            if (polys.any { inside(mid, it) }) return@filterNot true
            val len = length(w)
            if (len >= OFF_AXIS_MAX_LEN_M) return@filterNot false
            val a = kotlin.math.atan2((w.b.y - w.a.y).toDouble(), (w.b.x - w.a.x).toDouble())
            val dev90 = Math.toDegrees(abs(deviation(a - theta0, Math.PI / 2)))
            val dev45 = Math.toDegrees(abs(deviation(a - theta0, Math.PI / 4)))
            dev90 > OFF_AXIS_DEG && !(dev45 <= 6.0 && len >= 2f)
        }
        return withoutThroughWindowWalls(kept, roomWalls, polys)
    }

    private fun deviation(a: Double, step: Double): Double {
        var d = a % step
        if (d >= step / 2) d -= step
        if (d < -step / 2) d += step
        return d
    }

    private fun inside(p: Vec2, poly: List<Vec2>): Boolean {
        var inside = false
        var j = poly.size - 1
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    private fun distToSegment(p: Vec2, s: Wall): Float {
        val abx = s.b.x - s.a.x
        val aby = s.b.y - s.a.y
        val l2 = abx * abx + aby * aby
        if (l2 < 1e-9f) return dist(p, s.a)
        val t = (((p.x - s.a.x) * abx + (p.y - s.a.y) * aby) / l2).coerceIn(0f, 1f)
        return hypot(p.x - (s.a.x + t * abx), p.y - (s.a.y + t * aby))
    }

    private fun length(w: Wall) = dist(w.a, w.b)
    private fun dist(a: Vec2, b: Vec2) = hypot(a.x - b.x, a.y - b.y)
}
