package app.wlanheatmap.vision

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Findet senkrechte Kanten (Raumecken, Türzargen, Fensterrahmen) im Kamerabild.
 *
 * Senkrechte Linien der Welt laufen im Bild durch den Fluchtpunkt der Senkrechten, den ARCore über
 * die Schwerkraft kennt. Jeder Pixel mit einem Helligkeitssprung quer zu „seiner“ Linie durch den
 * Fluchtpunkt stimmt für diese Linie (Hough-Abstimmung, parametrisiert über den Schnittpunkt mit der
 * Bildmitte). Kräftige, lange Linien = senkrechte Kanten. Funktioniert auch an weißen Wänden, weil
 * Ecken durch unterschiedliche Beleuchtung der beiden Wandflächen sichtbar sind.
 */
object VerticalEdges {
    /** Kante als Bildpunkt auf der mittleren Zeile, mit Stärke (mittlerer Kontrast) und Länge (Anteil der Bildhöhe). */
    data class Edge(val u: Float, val v: Float, val strength: Float, val support: Float)

    private const val STEP = 2
    private const val MIN_GRAD = 12f
    private const val MIN_SUPPORT = 0.3f
    private const val MAX_TILT = 0.75f // |Oben·Blick| – bei steilem Blick nach oben/unten nicht auswerten

    fun detect(img: GrayImage, view: PinholeView): List<Edge> {
        val up = FloatArray(3)
        view.upInCamera(up)
        val ul = sqrt(up[0] * up[0] + up[1] * up[1] + up[2] * up[2])
        if (abs(up[2]) / ul > MAX_TILT) return emptyList()

        // Fluchtpunkt homogen: (fx·x + cx·W, −fy·y + cy·W, W) mit W = −z
        val wv = -up[2]
        val vx = view.fx * up[0] + view.cx * wv
        val vy = -view.fy * up[1] + view.cy * wv
        val atInfinity = abs(wv) < 1e-3f
        val ym = img.h / 2f
        val offset = img.w // Bins decken u ∈ [−w, 2w)
        val bins = 3 * img.w
        val acc = FloatArray(bins)
        val cnt = IntArray(bins)

        for (y in 1 until img.h - 1 step STEP) {
            for (x in 1 until img.w - 1 step STEP) {
                val gx = (img.at(x + 1, y) - img.at(x - 1, y)) * 0.5f
                val gy = (img.at(x, y + 1) - img.at(x, y - 1)) * 0.5f
                val g = hypot(gx, gy)
                if (g < MIN_GRAD) continue
                // Richtung der Linie durch den Fluchtpunkt an diesem Pixel
                var dx: Float
                var dy: Float
                if (atInfinity) {
                    dx = view.fx * up[0]
                    dy = -view.fy * up[1]
                } else {
                    dx = vx / wv - x
                    dy = vy / wv - y
                }
                val dl = hypot(dx, dy)
                if (dl < 1e-3f) continue
                dx /= dl
                dy /= dl
                if (abs(dy) < 0.5f) continue // Linie läuft eher waagerecht – kein Kandidat
                val across = abs(gx * -dy + gy * dx)
                val along = abs(gx * dx + gy * dy)
                if (across < 2f * along) continue
                // Schnitt mit der mittleren Zeile
                val ux = x + (ym - y) * dx / dy
                val b = (ux + offset).toInt()
                if (b !in 0 until bins) continue
                acc[b] += across
                cnt[b]++
            }
        }

        // Glätten und Spitzen suchen
        val sm = FloatArray(bins)
        val sc = FloatArray(bins)
        for (i in 1 until bins - 1) {
            sm[i] = (acc[i - 1] + 2 * acc[i] + acc[i + 1]) / 4
            sc[i] = max(cnt[i - 1], max(cnt[i], cnt[i + 1])).toFloat()
        }
        val rows = img.h / STEP.toFloat()
        val out = ArrayList<Edge>()
        for (i in 4 until bins - 4) {
            val v = sm[i]
            if (v <= 0f) continue
            var isMax = true
            for (k in -4..4) if (k != 0 && sm[i + k] > v) { isMax = false; break }
            if (!isMax) continue
            val support = sc[i] / rows
            if (support < MIN_SUPPORT) continue
            val u = i - offset + 0.5f
            if (u < 0f || u >= img.w) continue
            out += Edge(u, ym, v / max(1f, sc[i]), support)
        }
        return out
    }
}
