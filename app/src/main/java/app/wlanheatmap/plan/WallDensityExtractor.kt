package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Wände aus der kumulierten Wanddichte:
 *  1. Wandwert je Zelle = Treffer × Anteil der Treffer an allen Beobachtungen (Durchgänge dämpfen)
 *  2. Glättung mit einer Gauß-Kurve = Wahrscheinlichkeitsdichte
 *  3. Hough-Transformation über alle Zellen oberhalb einer relativen Schwelle; der stärkste Kamm wird
 *     zur Wand, per gewichteter Ausgleichsgerade auf das Dichtemaximum verfeinert, seine Zellen entfernt
 *  4. Länge der Wand = zusammenhängender Bereich entlang der Linie, in dem die Dichte hoch bleibt
 */
object WallDensityExtractor {
    // Abgestimmt am ersten echten Scan: Mit "Treffer − 0,5 × frei" fiel die Hälfte aller Trefferzellen weg,
    // auch die stärksten. Das Verhältnis p = h / (h + λ·frei) dämpft nur noch, statt auszulöschen.
    private const val FREE_LAMBDA = 0.3f
    private const val RIDGE_RATIO = 1.8f
    private const val RIDGE_SIDE_M = 0.25f
    private const val MIN_ABS_DENSITY = 0.6f
    private const val REL_THRESHOLD = 0.3f
    private const val MIN_LINE_CELLS = 12
    private const val BAND_M = 0.10f
    private const val SEGMENT_BAND_M = 0.07f
    private const val REMOVE_BAND_M = 0.15f
    private const val GAP_M = 0.4f
    private const val MIN_WALL_M = 0.6f
    private const val MIN_SEGMENT_CELLS = 8
    private const val MAX_LINES = 40
    private const val THETA_BINS = 180
    private const val RHO_BIN_M = 0.05f

    private val KERNEL: FloatArray = run {
        val sigma = 1.0f
        val k = FloatArray(7) { exp(-((it - 3) * (it - 3)) / (2 * sigma * sigma)) }
        val sum = k.sum()
        FloatArray(k.size) { k[it] / sum }
    }

    /** Geglättete Wanddichte samt Schwelle, ab der eine Zelle als Wand zählt. Null ohne Messungen. */
    fun densityMap(s: EvidenceSnapshot): DensityMap? {
        val n = s.w * s.h
        // Wandwert = Treffer × Wandwahrscheinlichkeit (Beta-Posterior aus Treffern und Durchgängen)
        //            × (1 − Möbelanteil laut über die Zeit gesammelter KI-Einstufung)
        val score = FloatArray(n) {
            val h = s.hits[it]
            if (h <= 0f) {
                0f
            } else {
                h * DepthModel.occupancy(h, s.free[it], FREE_LAMBDA) *
                    (1f - DepthModel.furnitureShare(s.furniture[it], s.wallSem[it]))
            }
        }
        val density = blur(score, s.w, s.h)

        // Relative Schwelle: 30 % des 95-%-Perzentils der positiven Dichte
        var positives = 0
        for (v in density) if (v > 0.05f) positives++
        if (positives == 0) return null
        val sorted = FloatArray(positives)
        var k = 0
        for (v in density) if (v > 0.05f) sorted[k++] = v
        sorted.sort()
        val p95 = sorted[((positives - 1) * 0.95f).toInt()]
        val threshold = max(MIN_ABS_DENSITY, REL_THRESHOLD * p95)
        return DensityMap(density, s.w, s.h, s.originX, s.originZ, s.cellM, threshold)
    }

    fun extract(s: EvidenceSnapshot): List<Wall> = densityMap(s)?.let { extract(s, it) } ?: emptyList()

    fun extract(s: EvidenceSnapshot, map: DensityMap): List<Wall> {
        val density = map.d
        val threshold = map.threshold

        var cellCount = 0
        for (v in density) if (v >= threshold) cellCount++
        if (cellCount < MIN_LINE_CELLS) return emptyList()
        val xs = FloatArray(cellCount)
        val ys = FloatArray(cellCount)
        val ws = FloatArray(cellCount)
        var c = 0
        for (j in 0 until s.h) {
            for (i in 0 until s.w) {
                val v = density[j * s.w + i]
                if (v >= threshold) {
                    xs[c] = (i + 0.5f) * s.cellM
                    ys[c] = (j + 0.5f) * s.cellM
                    ws[c] = v
                    c++
                }
            }
        }
        val alive = BooleanArray(cellCount) { true }

        // Hough-Akkumulator (theta 0..179°, rho in 5-cm-Klassen), gewichtet mit der Dichte
        val rhoMax = hypot(s.w.toFloat(), s.h.toFloat()) * s.cellM + 1f
        val rhoBins = (2 * rhoMax / RHO_BIN_M).toInt() + 2
        val cosT = FloatArray(THETA_BINS) { cos(it * PI / 180).toFloat() }
        val sinT = FloatArray(THETA_BINS) { sin(it * PI / 180).toFloat() }
        val acc = FloatArray(THETA_BINS * rhoBins)

        fun vote(ci: Int, sign: Float) {
            for (t in 0 until THETA_BINS) {
                val bin = ((xs[ci] * cosT[t] + ys[ci] * sinT[t] + rhoMax) / RHO_BIN_M).roundToInt()
                if (bin in 0 until rhoBins) acc[t * rhoBins + bin] += sign * ws[ci]
            }
        }
        for (ci in 0 until cellCount) vote(ci, 1f)

        val walls = ArrayList<Wall>()
        val minVotes = MIN_LINE_CELLS * threshold
        for (iteration in 0 until MAX_LINES) {
            var best = 0
            var bestVotes = 0f
            for (i in acc.indices) if (acc[i] > bestVotes) { bestVotes = acc[i]; best = i }
            if (bestVotes < minVotes) break

            val t = best / rhoBins
            val rho = (best % rhoBins) * RHO_BIN_M - rhoMax
            val nx = cosT[t]
            val ny = sinT[t]

            // Zellen im Band um die Hough-Linie
            val band = ArrayList<Int>()
            for (ci in 0 until cellCount) {
                if (alive[ci] && abs(xs[ci] * nx + ys[ci] * ny - rho) <= BAND_M) band += ci
            }
            if (band.isEmpty()) {
                acc[best] = 0f
                continue
            }

            // Gewichtete Ausgleichsgerade = Lage des Dichtemaximums quer zur Wand
            var sw = 0.0; var mx = 0.0; var my = 0.0
            for (ci in band) { sw += ws[ci]; mx += ws[ci] * xs[ci]; my += ws[ci] * ys[ci] }
            mx /= sw; my /= sw
            var sxx = 0.0; var syy = 0.0; var sxy = 0.0
            for (ci in band) {
                val dx = xs[ci] - mx; val dy = ys[ci] - my
                sxx += ws[ci] * dx * dx; syy += ws[ci] * dy * dy; sxy += ws[ci] * dx * dy
            }
            val theta = 0.5 * atan2(2 * sxy, sxx - syy)
            val ux = cos(theta).toFloat()
            val uy = sin(theta).toFloat()

            // Zusammenhängende Abschnitte entlang der Linie
            val inliers = ArrayList<Int>()
            for (ci in 0 until cellCount) {
                if (!alive[ci]) continue
                val perp = abs(-(xs[ci] - mx) * uy + (ys[ci] - my) * ux)
                if (perp <= SEGMENT_BAND_M) inliers += ci
            }
            fun along(ci: Int) = ((xs[ci] - mx) * ux + (ys[ci] - my) * uy).toFloat()
            val ordered = inliers.sortedBy { along(it) }
            var start = 0
            while (start < ordered.size) {
                var end = start
                while (end + 1 < ordered.size && along(ordered[end + 1]) - along(ordered[end]) <= GAP_M) end++
                val t0 = along(ordered[start])
                val t1 = along(ordered[end])
                val p0x = (mx + ux * t0).toFloat(); val p0y = (my + uy * t0).toFloat()
                val p1x = (mx + ux * t1).toFloat(); val p1y = (my + uy * t1).toFloat()
                if (t1 - t0 >= MIN_WALL_M && end - start + 1 >= MIN_SEGMENT_CELLS &&
                    isRidge(density, s.w, s.h, s.cellM, p0x, p0y, p1x, p1y)
                ) {
                    walls += Wall(
                        Vec2(s.originX + (mx + ux * t0).toFloat(), s.originZ + (my + uy * t0).toFloat()),
                        Vec2(s.originX + (mx + ux * t1).toFloat(), s.originZ + (my + uy * t1).toFloat()),
                    )
                }
                start = end + 1
            }

            // Verbrauchte Zellen entfernen (Streifen neben der Wand eingeschlossen) und ihre Stimmen zurücknehmen
            for (ci in 0 until cellCount) {
                if (!alive[ci]) continue
                val perp = abs(-(xs[ci] - mx) * uy + (ys[ci] - my) * ux)
                if (perp <= REMOVE_BAND_M) {
                    alive[ci] = false
                    vote(ci, -1f)
                }
            }
            for (ci in band) {
                if (alive[ci]) {
                    alive[ci] = false
                    vote(ci, -1f)
                }
            }
            acc[best] = 0f
        }
        return walls
    }

    /**
     * Kamm-Test: Auf der Linie muss die Dichte deutlich höher sein als 25 cm links und rechts davon.
     * Verhindert, dass durch eine diffuse Punktwolke (Möbel, Drift) parallele Scheinwände gelegt werden.
     */
    private fun isRidge(d: FloatArray, w: Int, h: Int, cell: Float, ax: Float, ay: Float, bx: Float, by: Float): Boolean {
        val len = hypot(bx - ax, by - ay)
        if (len < 1e-3f) return false
        val ux = (bx - ax) / len
        val uy = (by - ay) / len
        fun mean(off: Float): Float {
            var sum = 0f
            var cnt = 0
            var t = 0f
            while (t <= len) {
                val x = ax + ux * t - uy * off
                val y = ay + uy * t + ux * off
                val i = (x / cell).toInt()
                val j = (y / cell).toInt()
                sum += if (i in 0 until w && j in 0 until h) d[j * w + i] else 0f
                cnt++
                t += cell
            }
            return sum / cnt
        }
        val center = mean(0f)
        return center >= RIDGE_RATIO * max(mean(RIDGE_SIDE_M), mean(-RIDGE_SIDE_M))
    }

    private fun blur(src: FloatArray, w: Int, h: Int): FloatArray {
        val r = KERNEL.size / 2
        val tmp = FloatArray(src.size)
        val out = FloatArray(src.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                for (d in -r..r) {
                    val xx = x + d
                    if (xx in 0 until w) sum += src[y * w + xx] * KERNEL[d + r]
                }
                tmp[y * w + x] = sum
            }
        }
        for (y in 0 until h) {
            for (x in 0 until w) {
                var sum = 0f
                for (d in -r..r) {
                    val yy = y + d
                    if (yy in 0 until h) sum += tmp[yy * w + x] * KERNEL[d + r]
                }
                out[y * w + x] = sum
            }
        }
        return out
    }
}
