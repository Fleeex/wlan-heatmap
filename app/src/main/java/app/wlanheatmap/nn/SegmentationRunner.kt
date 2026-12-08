package app.wlanheatmap.nn

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.os.SystemClock
import android.util.Log
import app.wlanheatmap.plan.Mat4
import app.wlanheatmap.plan.WallEvidence
import app.wlanheatmap.plan.ViewRays
import com.google.ar.core.Camera
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.exceptions.NotYetAvailableException
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.exp

/** Letztes Segmentierungsergebnis samt Kameraansicht, um Weltpunkte nachträglich zu klassifizieren. */
class SegSnapshot(
    private val classes: ByteArray,
    private val w: Int,
    private val h: Int,
    private val viewProj: DoubleArray,
    /** Softmax-Wahrscheinlichkeit der gewählten Klasse je Pixel, 0..255. */
    private val probs: ByteArray? = null,
) {
    /** Pixelindex eines Weltpunkts; -1, wenn er außerhalb des damaligen Blickfelds liegt. */
    fun indexAt(x: Float, y: Float, z: Float): Int {
        val p = Mat4.projectToNdc(viewProj, x.toDouble(), y.toDouble(), z.toDouble()) ?: return -1
        if (abs(p[0]) > 1.0 || abs(p[1]) > 1.0) return -1
        val gx = ((p[0] + 1) / 2 * w).toInt().coerceIn(0, w - 1)
        val gy = ((1 - p[1]) / 2 * h).toInt().coerceIn(0, h - 1)
        return gy * w + gx
    }

    fun classAtIndex(i: Int) = classes[i].toInt() and 0xFF
    fun probAtIndex(i: Int) = if (probs == null) 1f else (probs[i].toInt() and 0xFF) / 255f

    /** Klasse an einem Weltpunkt; null, wenn der Punkt außerhalb des damaligen Blickfelds liegt. */
    fun classAt(x: Float, y: Float, z: Float): Int? {
        val i = indexAt(x, y, z)
        return if (i < 0) null else classAtIndex(i)
    }
}

/**
 * Führt ein SegFormer-ADE20K-Modell (ONNX) auf dem Kamerabild aus. Aus den Übergängen
 * Wand↔Boden bzw. Wand↔Decke entstehen Wandpunkte, indem die Kantenpixel als Strahlen
 * mit der bekannten Boden- bzw. Deckenebene geschnitten werden.
 */
class SegmentationRunner private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
) {
    @Volatile
    var snapshot: SegSnapshot? = null
        private set

    @Volatile
    var active = false
        private set

    /** Debug-Ansicht: eingefärbte KI-Klassen des letzten Bilds (nur wenn [debugEnabled]). */
    class DebugMask(val pixels: IntArray, val w: Int, val h: Int)

    @Volatile
    var debugEnabled = false

    @Volatile
    var debugMask: DebugMask? = null
        private set

    private fun colorize(classes: ByteArray) = IntArray(classes.size) { i ->
        when (val c = classes[i].toInt() and 0xFF) {
            Seg.WALL, Seg.BUILDING -> 0x99B0BEC5.toInt()
            Seg.FLOOR -> 0x998D6E63.toInt()
            Seg.CEILING -> 0x9981D4FA.toInt()
            Seg.WINDOW -> 0xCC00E5FF.toInt()
            Seg.DOOR -> 0xCC76FF03.toInt()
            Seg.CURTAIN -> 0x99CE93D8.toInt()
            else -> if (Seg.isFurniture(c)) 0xCCFF5252.toInt() else 0x33000000
        }
    }

    private val busy = AtomicBoolean(false)
    private val executor = Executors.newSingleThreadExecutor()
    private var lastStartMs = 0L

    /** Aufruf auf dem GL-Thread: bereitet das Eingabebild vor, die Inferenz läuft im Hintergrund. */
    fun maybeRun(
        frame: Frame,
        camera: Camera,
        viewW: Int,
        viewH: Int,
        floorY: Float?,
        ceilingY: Float?,
        evidence: WallEvidence,
    ) {
        val now = SystemClock.elapsedRealtime()
        if (viewW <= 0 || viewH <= 0 || busy.get() || now - lastStartMs < MIN_INTERVAL_MS) return
        val input = buildInput(frame, viewW, viewH) ?: return

        val proj = FloatArray(16)
        val view = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, 0.1f, 100f)
        camera.getViewMatrix(view, 0)
        val viewProj = Mat4.multiply(Mat4.toDouble(proj), Mat4.toDouble(view))
        val camX = camera.pose.tx()
        val camZ = camera.pose.tz()

        lastStartMs = now
        busy.set(true)
        executor.execute {
            try {
                infer(input, viewProj, floorY, ceilingY, evidence, camX, camZ)
            } catch (e: Exception) {
                Log.w(TAG, "Segmentierung fehlgeschlagen", e)
            } finally {
                busy.set(false)
            }
        }
    }

    fun close() {
        executor.shutdownNow()
        session.close()
    }

    /** Skaliert den sichtbaren Bildausschnitt (Anzeige-Ausrichtung) auf SIZE×SIZE, RGB, CHW, normalisiert. */
    private fun buildInput(frame: Frame, viewW: Int, viewH: Int): FloatArray? {
        val image = try {
            frame.acquireCameraImage()
        } catch (_: NotYetAvailableException) {
            return null
        }
        try {
            val iw = image.width
            val ih = image.height
            // Affine Abbildung Ansicht -> Kamerabild aus drei Eckpunkten
            val corners = floatArrayOf(0f, 0f, viewW.toFloat(), 0f, 0f, viewH.toFloat())
            val img = FloatArray(6)
            frame.transformCoordinates2d(Coordinates2d.VIEW, corners, Coordinates2d.IMAGE_PIXELS, img)

            val yP = image.planes[0]
            val uP = image.planes[1]
            val vP = image.planes[2]
            val yBuf = yP.buffer
            val uBuf = uP.buffer
            val vBuf = vP.buffer

            val plane = SIZE * SIZE
            val out = FloatArray(3 * plane)
            for (my in 0 until SIZE) {
                val v = (my + 0.5f) / SIZE
                for (mx in 0 until SIZE) {
                    val u = (mx + 0.5f) / SIZE
                    val ix = (img[0] + u * (img[2] - img[0]) + v * (img[4] - img[0])).toInt().coerceIn(0, iw - 1)
                    val iy = (img[1] + u * (img[3] - img[1]) + v * (img[5] - img[1])).toInt().coerceIn(0, ih - 1)
                    val y = yBuf.get(iy * yP.rowStride + ix * yP.pixelStride).toInt() and 0xFF
                    val cu = (uBuf.get((iy / 2) * uP.rowStride + (ix / 2) * uP.pixelStride).toInt() and 0xFF) - 128
                    val cv = (vBuf.get((iy / 2) * vP.rowStride + (ix / 2) * vP.pixelStride).toInt() and 0xFF) - 128
                    val r = (y + 1.402f * cv).coerceIn(0f, 255f) / 255f
                    val g = (y - 0.344f * cu - 0.714f * cv).coerceIn(0f, 255f) / 255f
                    val b = (y + 1.772f * cu).coerceIn(0f, 255f) / 255f
                    val i = my * SIZE + mx
                    out[i] = (r - MEAN[0]) / STD[0]
                    out[plane + i] = (g - MEAN[1]) / STD[1]
                    out[2 * plane + i] = (b - MEAN[2]) / STD[2]
                }
            }
            return out
        } finally {
            image.close()
        }
    }

    private fun infer(
        input: FloatArray,
        viewProj: DoubleArray,
        floorY: Float?,
        ceilingY: Float?,
        evidence: WallEvidence,
        camX: Float,
        camZ: Float,
    ) {
        val inputName = session.inputNames.first()
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, SIZE.toLong(), SIZE.toLong())).use { tensor ->
            session.run(mapOf(inputName to tensor)).use { result ->
                val out = result.get(0) as OnnxTensor
                val shape = out.info.shape // [1, Klassen, H, W]
                val classCount = shape[1].toInt()
                val h = shape[2].toInt()
                val w = shape[3].toInt()
                val logits = out.floatBuffer
                val plane = w * h
                val classes = ByteArray(plane)
                val probs = ByteArray(plane)
                for (i in 0 until plane) {
                    var best = 0
                    var bestV = -Float.MAX_VALUE
                    for (k in 0 until classCount) {
                        val value = logits.get(k * plane + i)
                        if (value > bestV) {
                            bestV = value
                            best = k
                        }
                    }
                    // Softmax-Wahrscheinlichkeit der besten Klasse = 1 / Σ exp(l_k − l_best)
                    var sum = 0.0
                    for (k in 0 until classCount) sum += exp((logits.get(k * plane + i) - bestV).toDouble())
                    classes[i] = best.toByte()
                    probs[i] = (255.0 / sum).toInt().coerceIn(0, 255).toByte()
                }
                snapshot = SegSnapshot(classes, w, h, viewProj, probs)
                if (debugEnabled) debugMask = DebugMask(colorize(classes), w, h)
                active = true
                addEdgePoints(classes, w, h, viewProj, floorY, ceilingY, evidence, camX, camZ)
            }
        }
    }

    private fun addEdgePoints(
        classes: ByteArray,
        w: Int,
        h: Int,
        viewProj: DoubleArray,
        floorY: Float?,
        ceilingY: Float?,
        evidence: WallEvidence,
        camX: Float,
        camZ: Float,
    ) {
        val rays = ViewRays(viewProj)
        val edges = BoundaryExtractor.extract(classes, w, h)
        val xz = FloatArray(2 * edges.size)
        var n = 0
        for (e in edges) {
            val planeY = (if (e.onCeiling) ceilingY else floorY) ?: continue
            val ray = rays.ray(2.0 * e.gx / w - 1.0, 1.0 - 2.0 * e.gy / h) ?: continue
            val p = ray.hitHorizontalPlane(planeY.toDouble(), MIN_RANGE_M, MAX_RANGE_M) ?: continue
            xz[2 * n] = p.x
            xz[2 * n + 1] = p.y
            n++
        }
        evidence.addPoints(xz, n, camX, camZ, EDGE_HIT_WEIGHT, EDGE_FREE_WEIGHT)
    }

    companion object {
        private const val TAG = "SegmentationRunner"
        const val MODEL_ASSET = "segformer_ade_b0.onnx"
        private const val SIZE = 512
        private const val MIN_INTERVAL_MS = 800L
        private const val MIN_RANGE_M = 0.5
        private const val MAX_RANGE_M = 6.0
        private const val EDGE_HIT_WEIGHT = 0.5f
        private const val EDGE_FREE_WEIGHT = 0.15f
        private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
        private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

        /** Null, wenn das Modell nicht im APK liegt oder nicht geladen werden kann. */
        fun create(context: Context): SegmentationRunner? = try {
            val bytes = context.assets.open(MODEL_ASSET).use { it.readBytes() }
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
            SegmentationRunner(env, env.createSession(bytes, options))
        } catch (e: Exception) {
            Log.w(TAG, "KI-Modell nicht verfügbar: ${e.message}")
            null
        }
    }
}
