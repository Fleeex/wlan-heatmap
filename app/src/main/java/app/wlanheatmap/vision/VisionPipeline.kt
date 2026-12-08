package app.wlanheatmap.vision

import android.os.SystemClock
import android.util.Log
import app.wlanheatmap.model.Wall
import app.wlanheatmap.nn.Seg
import app.wlanheatmap.nn.SegSnapshot
import app.wlanheatmap.plan.EdgeEvidence
import app.wlanheatmap.plan.WallEvidence
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Zusätzliche Bildauswertung im Hintergrund, drei unabhängige Arbeiter:
 *  - senkrechte Kanten → Blickrichtungen → [edges] (Ecken-Triangulation), dazu Schlüsselbilder
 *  - KI-Tiefe → auf ARCore-Tiefe skaliert → Wandpunkte in [evidence]
 *  - Stereo mit großer Basis (Plane-Sweep) → verfeinerte Wandlagen als Treffer in [evidence]
 * Jeder Arbeiter überspringt Bilder, solange er noch beschäftigt ist.
 */
class VisionPipeline(private val evidence: WallEvidence, val edges: EdgeEvidence) {
    val keyframes = KeyframeStore()

    @Volatile var mono: MonoDepthRunner? = null

    private val edgeExec = Executors.newSingleThreadExecutor()
    private val monoExec = Executors.newSingleThreadExecutor()
    private val sweepExec = Executors.newSingleThreadExecutor()
    private val edgeBusy = AtomicBoolean(false)
    private val monoBusy = AtomicBoolean(false)
    private val sweepBusy = AtomicBoolean(false)
    private var lastSweepMs = 0L

    // Statistik für die Debug-Anzeige
    @Volatile var lastEdges = 0
        private set
    @Volatile var monoState = "–"
        private set
    @Volatile var stereoWalls = 0
        private set

    val wantsGray get() = !edgeBusy.get()
    val wantsMono get() = mono != null && !monoBusy.get()

    fun onGray(img: GrayImage, view: PinholeView) {
        if (!edgeBusy.compareAndSet(false, true)) return
        edgeExec.execute {
            try {
                val found = VerticalEdges.detect(img, view)
                val dir = FloatArray(3)
                for (e in found) {
                    view.rayDir(e.u, e.v, dir)
                    edges.addBearing(view.camX, view.camZ, dir[0], dir[2], weight = e.support)
                }
                lastEdges = found.size
                keyframes.offer(Keyframe(img.half(), view.scaled(0.5f, 0.5f)))
            } catch (e: Exception) {
                Log.w(TAG, "Kanten fehlgeschlagen", e)
            } finally {
                edgeBusy.set(false)
            }
        }
    }

    /**
     * [chw]: RGB-Eingabe für die KI-Tiefe ([MonoDepthRunner.WIDTH]×[MonoDepthRunner.HEIGHT]) in derselben
     * Ausrichtung wie [view] (Sensor); [samples]: ARCore-Tiefe desselben Bilds zur Skalierung.
     */
    fun onMono(chw: FloatArray, view: PinholeView, samples: DepthSamples, floorY: Float, ceilingY: Float?, seg: SegSnapshot?) {
        val runner = mono ?: return
        if (!monoBusy.compareAndSet(false, true)) return
        monoExec.execute {
            try {
                val pred = runner.run(chw) ?: return@execute
                val gw = MonoDepthRunner.WIDTH
                val gh = MonoDepthRunner.HEIGHT
                val p = FloatArray(samples.n)
                val inv = FloatArray(samples.n)
                var n = 0
                for (i in 0 until samples.n) {
                    val gx = (samples.u[i] * gw).toInt().coerceIn(0, gw - 1)
                    val gy = (samples.v[i] * gh).toInt().coerceIn(0, gh - 1)
                    p[n] = pred[gy * gw + gx]
                    inv[n] = 1f / samples.d[i]
                    n++
                }
                val fit = ScaleFit.fit(p, inv, n)
                if (fit == null || fit.relError > 0.25f) {
                    monoState = "keine Skalierung (${samples.n} Tiefenwerte)"
                    return@execute
                }
                val pts = MonoDepthGeometry.points(pred, gw, gh, fit, view, floorY, ceilingY)
                // KI-Segmentierung: Fenster, Möbel, Decke, Boden nicht als Wand eintragen
                val keep = BooleanArray(pts.n) { true }
                if (seg != null) {
                    for (i in 0 until pts.n) {
                        val si = seg.indexAt(pts.xz[2 * i], pts.worldY[i], pts.xz[2 * i + 1])
                        if (si < 0 || seg.probAtIndex(si) < 0.4f) continue
                        val c = seg.classAtIndex(si)
                        if (c == Seg.WINDOW || c == Seg.CEILING || c == Seg.FLOOR || Seg.isFurniture(c)) keep[i] = false
                    }
                }
                var k = 0
                for (i in 0 until pts.n) if (keep[i]) {
                    pts.xz[2 * k] = pts.xz[2 * i]
                    pts.xz[2 * k + 1] = pts.xz[2 * i + 1]
                    pts.weights[k] = pts.weights[i]
                    pts.sigmas[k] = pts.sigmas[i]
                    k++
                }
                evidence.addPoints(pts.xz, k, view.camX, view.camZ, 1f, 0.15f, weights = pts.weights, sigmas = pts.sigmas)
                monoState = "$k Wandpunkte, Fehler ${(fit.relError * 100).toInt()} %"
            } catch (e: Exception) {
                Log.w(TAG, "KI-Tiefe fehlgeschlagen", e)
            } finally {
                monoBusy.set(false)
            }
        }
    }

    /** Verfeinert bekannte Wände per Stereo (höchstens alle 5 s, bis zu 10 Wände). */
    fun maybeSweep(walls: List<Wall>, floorY: Float?) {
        val fy = floorY ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastSweepMs < SWEEP_INTERVAL_MS || walls.isEmpty() || keyframes.size < 3) return
        if (!sweepBusy.compareAndSet(false, true)) return
        lastSweepMs = now
        val frames = keyframes.snapshot()
        val todo = walls.sortedByDescending { kotlin.math.hypot(it.b.x - it.a.x, it.b.y - it.a.y) }.take(10)
        sweepExec.execute {
            try {
                var ok = 0
                for (w in todo) {
                    val r = PlaneSweep.refine(w, fy, frames) ?: continue
                    ok++
                    // Bestätigte Wandlage als Treffer eintragen (Gewicht nach Deutlichkeit), ohne freien Raum
                    val len = kotlin.math.hypot(r.wall.b.x - r.wall.a.x, r.wall.b.y - r.wall.a.y)
                    val steps = (len / 0.05f).toInt().coerceAtLeast(2)
                    val xz = FloatArray(2 * steps)
                    for (i in 0 until steps) {
                        val t = i / (steps - 1f)
                        xz[2 * i] = r.wall.a.x + (r.wall.b.x - r.wall.a.x) * t
                        xz[2 * i + 1] = r.wall.a.y + (r.wall.b.y - r.wall.a.y) * t
                    }
                    evidence.addPoints(xz, steps, 0f, 0f, STEREO_WEIGHT * r.sharpness * r.views, 0f)
                }
                stereoWalls = ok
            } catch (e: Exception) {
                Log.w(TAG, "Stereo fehlgeschlagen", e)
            } finally {
                sweepBusy.set(false)
            }
        }
    }

    fun clear() {
        keyframes.clear()
        edges.clear()
    }

    fun close() {
        edgeExec.shutdownNow()
        monoExec.shutdownNow()
        sweepExec.shutdownNow()
        mono?.close()
    }

    private companion object {
        const val TAG = "Vision"
        const val SWEEP_INTERVAL_MS = 5000L
        const val STEREO_WEIGHT = 3f
    }
}
