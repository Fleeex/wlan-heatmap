package app.wlanheatmap.ar

import app.wlanheatmap.nn.Seg
import app.wlanheatmap.nn.SegSnapshot
import app.wlanheatmap.plan.DepthModel
import app.wlanheatmap.plan.WallEvidence
import com.google.ar.core.Camera
import com.google.ar.core.Frame
import com.google.ar.core.exceptions.NotYetAvailableException
import java.nio.ByteOrder

/**
 * Rechnet das ARCore-Tiefenbild in Weltkoordinaten um und trägt Wandpunkte in die Draufsicht-Karte ein.
 *
 *  1. Normalen: Für jeden Pixel wird aus den Nachbarn die Flächenausrichtung bestimmt; nur senkrechte
 *     Flächen zählen als Wand (Decke, Boden, Tisch- und Bettflächen fallen heraus).
 *  2. Messfehler-Modell: Gewicht = Konfidenz × inverse Varianz (σ wächst ~ d²), Unsicherheit wird
 *     entlang des Sichtstrahls verteilt ([DepthModel]).
 *  3. KI-Einstufung mit Konfidenz: Wand/Möbel werden je Zelle über die Zeit gesammelt statt pro Bild
 *     hart verworfen; Fensterpunkte (hinter Glas gemessen) werden zu Strahlen durch die Wand.
 */
object DepthCollector {
    private const val MIN_DEPTH_M = 0.3f
    private const val MAX_DEPTH_M = 4.5f
    private const val MIN_CONFIDENCE = 100 // 0..255
    private const val NEIGHBOR = 2
    private const val MIN_SEM_PROB = 0.4f

    // Höhenband. Mit Normalen-Test: breit (Wand von 0,5 m bis knapp unter die Decke).
    // Ohne berechenbare Normale (Randpixel, Lücken): das sichere schmale Band.
    private const val WIDE_MIN_M = 0.5f
    private const val WIDE_MAX_M = 2.4f
    private const val NARROW_MIN_M = 1.0f
    private const val NARROW_MAX_M = 1.9f
    private const val CEILING_MARGIN_M = 0.2f
    private const val FREE_WEIGHT = 0.3f

    /** Statistik des letzten Tiefenbilds – für die Debug-Anzeige. */
    @Volatile var lastWallPoints = 0
        private set
    @Volatile var lastRejectedNormal = 0
        private set
    @Volatile var lastRejectedHeight = 0
        private set

    // Nur vom GL-Thread benutzt: wiederverwendete Puffer statt Allokation pro Bild/Pixel.
    private var px = FloatArray(0)
    private var py = FloatArray(0)
    private var pz = FloatArray(0)
    private var pd = FloatArray(0)
    private var pc = IntArray(0)
    private var out = FloatArray(0)
    private var outW = FloatArray(0)
    private var outS = FloatArray(0)
    private var semXZ = FloatArray(0)
    private var semW = FloatArray(0)
    private var furnXZ = FloatArray(0)
    private var furnW = FloatArray(0)
    private var doorBuf = FloatArray(0)
    private var windowBuf = FloatArray(0)
    private val m = FloatArray(16)

    // Zuverlässige Tiefenwerte des letzten Bilds (normierte Bildkoordinaten) – zum Skalieren der KI-Tiefe
    private var sampleU = FloatArray(0)
    private var sampleV = FloatArray(0)
    private var sampleD = FloatArray(0)
    private var sampleN = 0

    fun lastSamples() = app.wlanheatmap.vision.DepthSamples(
        sampleU.copyOf(sampleN), sampleV.copyOf(sampleN), sampleD.copyOf(sampleN), sampleN,
    )

    private fun ensure(n: Int) {
        if (px.size >= n) return
        px = FloatArray(n); py = FloatArray(n); pz = FloatArray(n); pd = FloatArray(n); pc = IntArray(n)
        out = FloatArray(2 * n); outW = FloatArray(n); outS = FloatArray(n)
        semXZ = FloatArray(2 * n); semW = FloatArray(n)
        furnXZ = FloatArray(2 * n); furnW = FloatArray(n)
        doorBuf = FloatArray(2 * n); windowBuf = FloatArray(2 * n)
    }

    /** @return true, wenn ein Tiefenbild verarbeitet wurde. */
    fun collect(
        frame: Frame,
        camera: Camera,
        floorY: Float,
        evidence: WallEvidence,
        segmentation: SegSnapshot? = null,
        ceilingY: Float? = null,
    ): Boolean {
        val ceilingMax = ceilingY?.let { it - floorY - CEILING_MARGIN_M }
        val wideMax = ceilingMax?.let { minOf(WIDE_MAX_M, it) } ?: WIDE_MAX_M
        val narrowMax = ceilingMax?.let { minOf(NARROW_MAX_M, it) } ?: NARROW_MAX_M
        val depth = try {
            frame.acquireRawDepthImage16Bits()
        } catch (_: NotYetAvailableException) {
            return false
        }
        val conf = try {
            frame.acquireRawDepthConfidenceImage()
        } catch (_: NotYetAvailableException) {
            depth.close()
            return false
        }
        try {
            val w = depth.width
            val h = depth.height
            ensure(w * h)
            val dPlane = depth.planes[0]
            val dBuf = dPlane.buffer.order(ByteOrder.nativeOrder()).asShortBuffer()
            val dRow = dPlane.rowStride / 2
            val dPix = dPlane.pixelStride / 2
            val cPlane = conf.planes[0]
            val cBuf = cPlane.buffer
            val cRow = cPlane.rowStride
            val cPix = cPlane.pixelStride

            val intr = camera.imageIntrinsics
            val dims = intr.imageDimensions
            val fx = intr.focalLength[0] * w / dims[0]
            val fy = intr.focalLength[1] * h / dims[1]
            val cx = intr.principalPoint[0] * w / dims[0]
            val cy = intr.principalPoint[1] * h / dims[1]
            val pose = camera.pose
            pose.toMatrix(m, 0) // spaltenweise 4x4: Kamera -> Welt

            if (sampleU.size < w * h) {
                sampleU = FloatArray(w * h); sampleV = FloatArray(w * h); sampleD = FloatArray(w * h)
            }
            sampleN = 0
            // Durchgang 1: alle gültigen Pixel in Weltkoordinaten
            for (v in 0 until h) {
                for (u in 0 until w) {
                    val k = v * w + u
                    pd[k] = 0f
                    val mm = dBuf.get(v * dRow + u * dPix).toInt() and 0xFFFF
                    if (mm == 0) continue
                    val d = mm / 1000f
                    if (d < MIN_DEPTH_M || d > MAX_DEPTH_M) continue
                    val c = cBuf.get(v * cRow + u * cPix).toInt() and 0xFF
                    if (c < MIN_CONFIDENCE) continue
                    // Kamerakoordinaten (OpenGL: +X rechts, +Y oben, -Z nach vorn)
                    val lx = (u - cx) / fx * d
                    val ly = -(v - cy) / fy * d
                    val lz = -d
                    px[k] = m[0] * lx + m[4] * ly + m[8] * lz + m[12]
                    py[k] = m[1] * lx + m[5] * ly + m[9] * lz + m[13]
                    pz[k] = m[2] * lx + m[6] * ly + m[10] * lz + m[14]
                    pd[k] = d
                    pc[k] = c
                    if (c >= 180 && (u + v) % 2 == 0) {
                        sampleU[sampleN] = (u + 0.5f) / w
                        sampleV[sampleN] = (v + 0.5f) / h
                        sampleD[sampleN] = d
                        sampleN++
                    }
                }
            }

            // Durchgang 2: Normalen-Test, Gewichte, KI-Einstufung
            var n = 0
            var nSem = 0
            var nFurn = 0
            var nDoor = 0
            var nWindow = 0
            var rejNormal = 0
            var rejHeight = 0
            for (v in 0 until h) {
                for (u in 0 until w) {
                    val k = v * w + u
                    val d = pd[k]
                    if (d == 0f) continue
                    val height = py[k] - floorY

                    val vertical = normalVertical(u, v, w, h, d)
                    if (vertical == false) {
                        rejNormal++
                        continue
                    }
                    val (lo, hi) = if (vertical == true) WIDE_MIN_M to wideMax else NARROW_MIN_M to narrowMax
                    if (height < lo || height > hi) {
                        rejHeight++
                        continue
                    }

                    val wgt = DepthModel.weight(d, pc[k])
                    val sigma = DepthModel.sigmaM(d)
                    val wx = px[k]
                    val wz = pz[k]

                    if (segmentation != null) {
                        val si = segmentation.indexAt(wx, py[k], wz)
                        if (si >= 0) {
                            val cls = segmentation.classAtIndex(si)
                            val prob = segmentation.probAtIndex(si)
                            if (prob >= MIN_SEM_PROB) {
                                when {
                                    cls == Seg.WINDOW -> {
                                        // Durch Glas gemessen: kein Wandtreffer, sondern ein Strahl durch die Wand
                                        windowBuf[2 * nWindow] = wx
                                        windowBuf[2 * nWindow + 1] = wz
                                        nWindow++
                                        continue
                                    }
                                    cls == Seg.CEILING || cls == Seg.FLOOR -> {
                                        rejNormal++
                                        continue
                                    }
                                    Seg.isFurniture(cls) -> {
                                        furnXZ[2 * nFurn] = wx
                                        furnXZ[2 * nFurn + 1] = wz
                                        furnW[nFurn] = wgt * prob
                                        nFurn++
                                    }
                                    else -> {
                                        if (cls == Seg.DOOR) {
                                            doorBuf[2 * nDoor] = wx
                                            doorBuf[2 * nDoor + 1] = wz
                                            nDoor++
                                        }
                                        if (Seg.isWallish(cls)) {
                                            semXZ[2 * nSem] = wx
                                            semXZ[2 * nSem + 1] = wz
                                            semW[nSem] = wgt * prob
                                            nSem++
                                        }
                                    }
                                }
                            }
                        }
                    }
                    out[2 * n] = wx
                    out[2 * n + 1] = wz
                    outW[n] = wgt
                    outS[n] = sigma
                    n++
                }
            }
            evidence.addPoints(out, n, pose.tx(), pose.tz(), 1f, FREE_WEIGHT, weights = outW, sigmas = outS)
            if (nSem > 0) evidence.addSemantic(semXZ, semW, nSem, isFurniture = false)
            if (nFurn > 0) evidence.addSemantic(furnXZ, furnW, nFurn, isFurniture = true)
            if (nDoor > 0) evidence.addOpeningPoints(doorBuf, nDoor, isDoor = true)
            if (nWindow > 0) evidence.addOpeningRays(windowBuf, nWindow, pose.tx(), pose.tz(), isDoor = false)
            lastWallPoints = n
            lastRejectedNormal = rejNormal
            lastRejectedHeight = rejHeight
            return true
        } finally {
            depth.close()
            conf.close()
        }
    }

    /** true = senkrechte Fläche, false = waagerecht/schräg, null = Normale nicht bestimmbar. */
    private fun normalVertical(u: Int, v: Int, w: Int, h: Int, d: Float): Boolean? {
        val s = NEIGHBOR
        if (u < s || v < s || u >= w - s || v >= h - s) return null
        val l = v * w + (u - s)
        val r = v * w + (u + s)
        val up = (v - s) * w + u
        val dn = (v + s) * w + u
        if (pd[l] == 0f || pd[r] == 0f || pd[up] == 0f || pd[dn] == 0f) return null
        if (DepthModel.isDiscontinuous(d, pd[l]) || DepthModel.isDiscontinuous(d, pd[r]) ||
            DepthModel.isDiscontinuous(d, pd[up]) || DepthModel.isDiscontinuous(d, pd[dn])
        ) {
            return null
        }
        val ny = DepthModel.verticalComponent(
            px[l], py[l], pz[l], px[r], py[r], pz[r],
            px[up], py[up], pz[up], px[dn], py[dn], pz[dn],
        ) ?: return null
        return ny <= DepthModel.MAX_VERTICAL_NORMAL
    }
}
