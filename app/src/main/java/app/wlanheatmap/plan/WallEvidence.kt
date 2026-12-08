package app.wlanheatmap.plan

import kotlinx.serialization.Serializable
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Eine Rasterzelle für den Export: Treffer (Wandhinweise) und Durchgänge (freier Raum). */
@Serializable
data class EvidenceCell(
    val x: Float,
    val z: Float,
    val hits: Float,
    val free: Float,
    /** Treffer, die die KI als Tür bzw. Fenster eingestuft hat. */
    val door: Float = 0f,
    val window: Float = 0f,
    /** KI-Beobachtungen „Möbel“ bzw. „Wand“ (über die Zeit gesammelt, mit KI-Konfidenz gewichtet). */
    val furniture: Float = 0f,
    val wallSem: Float = 0f,
)

/** Kopie des belegten Ausschnitts der Karte. Zelle (i, j) hat den Mittelpunkt originX + (i+0.5)*cellM. */
class EvidenceSnapshot(
    val w: Int,
    val h: Int,
    val hits: FloatArray,
    val free: FloatArray,
    val originX: Float,
    val originZ: Float,
    val cellM: Float,
    val hitCells: Int,
    val door: FloatArray = FloatArray(w * h),
    val window: FloatArray = FloatArray(w * h),
    val furniture: FloatArray = FloatArray(w * h),
    val wallSem: FloatArray = FloatArray(w * h),
)

/**
 * Kumulierte Wandbeweise in der Draufsicht: pro Zelle die gewichtete Zahl der Treffer
 * (Tiefen- und KI-Kantenpunkte) und die Zahl der Strahlen, die ungehindert hindurchgingen.
 * Daraus entsteht die Wanddichte, auf der [WallDensityExtractor] die Wände sucht.
 * Dichtes Raster über ±20 m um den Startpunkt; Zugriffe sind thread-sicher.
 */
class WallEvidence(val cellM: Float = 0.05f, private val size: Int = 800) {
    private val hits = FloatArray(size * size)
    private val free = FloatArray(size * size)
    private val door = FloatArray(size * size)
    private val window = FloatArray(size * size)
    private val furniture = FloatArray(size * size)
    private val wallSem = FloatArray(size * size)
    private val half = size / 2
    private var minI = Int.MAX_VALUE
    private var maxI = -1
    private var minJ = Int.MAX_VALUE
    private var maxJ = -1

    @Volatile
    var version = 0
        private set

    private fun index(v: Float) = floor(v / cellM).toInt() + half

    /**
     * Trägt [count] Treffer ein ([xz] = Paare x, z). Entlang des Strahls von der Kamera
     * ([camX], [camZ]) zum Treffer wird freier Raum vermerkt (nicht für jeden Punkt, höchstens [maxRays]).
     */
    @Synchronized
    fun addPoints(
        xz: FloatArray,
        count: Int,
        camX: Float,
        camZ: Float,
        hitWeight: Float,
        freeWeight: Float,
        maxRays: Int = 300,
        weights: FloatArray? = null,
        sigmas: FloatArray? = null,
    ) {
        if (count <= 0) return
        val stride = max(1, count / maxRays)
        for (p in 0 until count) {
            val px = xz[2 * p]
            val pz = xz[2 * p + 1]
            val wgt = weights?.get(p) ?: 1f
            val sigma = sigmas?.get(p) ?: 0f
            if (sigma > cellM) {
                // Unsicherheit liegt vor allem in Blickrichtung: Treffer entlang des Strahls verteilen (−σ, 0, +σ)
                val dx = px - camX
                val dz = pz - camZ
                val dist = hypot(dx, dz)
                if (dist > 1e-3f) {
                    val ux = dx / dist * sigma
                    val uz = dz / dist * sigma
                    addHit(px - ux, pz - uz, hitWeight * wgt * 0.25f)
                    addHit(px + ux, pz + uz, hitWeight * wgt * 0.25f)
                    addHit(px, pz, hitWeight * wgt * 0.5f)
                } else {
                    addHit(px, pz, hitWeight * wgt)
                }
            } else {
                addHit(px, pz, hitWeight * wgt)
            }
            if (freeWeight > 0f && p % stride == 0) carve(camX, camZ, px, pz, freeWeight * stride * wgt, 2 * sigma)
        }
        version++
    }

    private fun addHit(x: Float, z: Float, w: Float) {
        val i = index(x)
        val j = index(z)
        if (i !in 0 until size || j !in 0 until size) return
        hits[j * size + i] += w
        touch(i, j)
    }

    /** KI-Einstufung eines Wandpunkts über die Zeit sammeln: [isFurniture] = Möbel, sonst Wand. */
    @Synchronized
    fun addSemantic(xz: FloatArray, weights: FloatArray, count: Int, isFurniture: Boolean) {
        val target = if (isFurniture) furniture else wallSem
        for (p in 0 until count) {
            val i = index(xz[2 * p])
            val j = index(xz[2 * p + 1])
            if (i !in 0 until size || j !in 0 until size) continue
            target[j * size + i] += weights[p]
            touch(i, j)
        }
        version++
    }

    /** Trägt Punkte ein, die die KI als Tür ([isDoor]) bzw. Fenster eingestuft hat (zusätzlich zu den Wandtreffern). */
    @Synchronized
    fun addOpeningPoints(xz: FloatArray, count: Int, isDoor: Boolean, weight: Float = 1f) {
        val target = if (isDoor) door else window
        for (p in 0 until count) {
            val i = index(xz[2 * p])
            val j = index(xz[2 * p + 1])
            if (i !in 0 until size || j !in 0 until size) continue
            target[j * size + i] += weight
            touch(i, j)
        }
        version++
    }

    /**
     * Strahlen von der Kamera zu Punkten hinter einer Öffnung (z. B. durch Fensterglas gemessen):
     * Öffnungs-Hinweise werden entlang des ganzen Strahls eingetragen. Wo die Strahlen eine Wand
     * kreuzen, bündeln sie sich – dort findet [OpeningDetector] das Fenster.
     */
    @Synchronized
    fun addOpeningRays(xz: FloatArray, count: Int, camX: Float, camZ: Float, isDoor: Boolean, maxRays: Int = 200, weight: Float = 1f) {
        if (count <= 0) return
        val target = if (isDoor) door else window
        val stride = max(1, count / maxRays)
        var p = 0
        while (p < count) {
            val dx = xz[2 * p] - camX
            val dz = xz[2 * p + 1] - camZ
            val dist = hypot(dx, dz)
            if (dist > 0.6f) {
                val ux = dx / dist
                val uz = dz / dist
                var d = 0.5f
                var lastI = -1
                var lastJ = -1
                while (d < dist) {
                    val i = index(camX + ux * d)
                    val j = index(camZ + uz * d)
                    if ((i != lastI || j != lastJ) && i in 0 until size && j in 0 until size) {
                        target[j * size + i] += weight * stride
                        touch(i, j)
                    }
                    lastI = i
                    lastJ = j
                    d += cellM * 0.8f
                }
            }
            p += stride
        }
        version++
    }

    /** Lädt gespeicherte Zellen (z. B. aus einem Projekt) und rechnet sie mit [transform] in dieses Raster um. */
    @Synchronized
    fun importCells(cells: List<EvidenceCell>, transform: app.wlanheatmap.model.Transform2) {
        for (c in cells) {
            val p = transform.apply(app.wlanheatmap.model.Vec2(c.x, c.z))
            val i = index(p.x)
            val j = index(p.y)
            if (i !in 0 until size || j !in 0 until size) continue
            val k = j * size + i
            hits[k] += c.hits
            free[k] += c.free
            door[k] += c.door
            window[k] += c.window
            furniture[k] += c.furniture
            wallSem[k] += c.wallSem
            touch(i, j)
        }
        version++
    }

    private fun carve(cx: Float, cz: Float, px: Float, pz: Float, weight: Float, extraMargin: Float = 0f) {
        val dx = px - cx
        val dz = pz - cz
        val dist = hypot(dx, dz)
        val stopAt = dist - max(CARVE_MARGIN_M + 0.05f * dist, extraMargin)
        if (stopAt <= CARVE_START_M) return
        val ux = dx / dist
        val uz = dz / dist
        var d = CARVE_START_M
        var lastI = -1
        var lastJ = -1
        while (d < stopAt) {
            val i = index(cx + ux * d)
            val j = index(cz + uz * d)
            if ((i != lastI || j != lastJ) && i in 0 until size && j in 0 until size) {
                free[j * size + i] += weight
                touch(i, j)
            }
            lastI = i
            lastJ = j
            d += cellM * 0.8f
        }
    }

    private fun touch(i: Int, j: Int) {
        if (i < minI) minI = i
        if (i > maxI) maxI = i
        if (j < minJ) minJ = j
        if (j > maxJ) maxJ = j
    }

    @Synchronized
    fun snapshot(): EvidenceSnapshot? {
        if (maxI < 0) return null
        val i0 = max(0, minI - MARGIN)
        val i1 = min(size - 1, maxI + MARGIN)
        val j0 = max(0, minJ - MARGIN)
        val j1 = min(size - 1, maxJ + MARGIN)
        val w = i1 - i0 + 1
        val h = j1 - j0 + 1
        val hitsCopy = FloatArray(w * h)
        val freeCopy = FloatArray(w * h)
        val doorCopy = FloatArray(w * h)
        val windowCopy = FloatArray(w * h)
        val furnCopy = FloatArray(w * h)
        val semCopy = FloatArray(w * h)
        for (j in 0 until h) {
            System.arraycopy(furniture, (j0 + j) * size + i0, furnCopy, j * w, w)
            System.arraycopy(wallSem, (j0 + j) * size + i0, semCopy, j * w, w)
            System.arraycopy(hits, (j0 + j) * size + i0, hitsCopy, j * w, w)
            System.arraycopy(free, (j0 + j) * size + i0, freeCopy, j * w, w)
            System.arraycopy(door, (j0 + j) * size + i0, doorCopy, j * w, w)
            System.arraycopy(window, (j0 + j) * size + i0, windowCopy, j * w, w)
        }
        var cells = 0
        for (v in hitsCopy) if (v >= 0.5f) cells++
        return EvidenceSnapshot(
            w, h, hitsCopy, freeCopy, (i0 - half) * cellM, (j0 - half) * cellM, cellM, cells, doorCopy, windowCopy,
            furnCopy, semCopy,
        )
    }

    /** Alle Zellen mit Treffern, mit [transform] umgerechnet (z. B. in Etagen-Koordinaten). */
    @Synchronized
    fun exportCells(transform: app.wlanheatmap.model.Transform2 = app.wlanheatmap.model.Transform2.IDENTITY): List<EvidenceCell> {
        if (maxI < 0) return emptyList()
        val out = ArrayList<EvidenceCell>()
        fun r(v: Float) = Math.round(v * 100f) / 100f
        for (j in minJ..maxJ) {
            for (i in minI..maxI) {
                val k = j * size + i
                if (hits[k] >= 0.5f || door[k] > 0f || window[k] > 0f || furniture[k] > 0f) {
                    val p = transform.apply(app.wlanheatmap.model.Vec2((i - half + 0.5f) * cellM, (j - half + 0.5f) * cellM))
                    out += EvidenceCell(
                        x = r(p.x),
                        z = r(p.y),
                        hits = r(hits[k]),
                        free = r(free[k]),
                        door = r(door[k]),
                        window = r(window[k]),
                        furniture = r(furniture[k]),
                        wallSem = r(wallSem[k]),
                    )
                }
            }
        }
        return out
    }

    @Synchronized
    fun clear() {
        hits.fill(0f)
        free.fill(0f)
        door.fill(0f)
        window.fill(0f)
        furniture.fill(0f)
        wallSem.fill(0f)
        minI = Int.MAX_VALUE; maxI = -1; minJ = Int.MAX_VALUE; maxJ = -1
        version++
    }

    private companion object {
        const val CARVE_START_M = 0.2f
        const val CARVE_MARGIN_M = 0.15f
        const val MARGIN = 3
    }
}
