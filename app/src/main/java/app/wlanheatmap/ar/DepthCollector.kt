package app.wlanheatmap.ar

import app.wlanheatmap.nn.Seg
import app.wlanheatmap.nn.SegSnapshot
import app.wlanheatmap.plan.WallEvidence
import com.google.ar.core.Camera
import com.google.ar.core.Frame
import com.google.ar.core.exceptions.NotYetAvailableException
import java.nio.ByteOrder

/**
 * Rechnet das ARCore-Tiefenbild in Weltkoordinaten um und trägt Punkte in Wandhöhe
 * (0,8–2,2 m über dem Boden) in die Draufsicht-Karte ein.
 */
object DepthCollector {
    private const val MIN_DEPTH_M = 0.3f
    private const val MAX_DEPTH_M = 5f
    private const val MIN_CONFIDENCE = 130 // 0..255
    private const val MIN_HEIGHT_M = 0.8f
    private const val MAX_HEIGHT_M = 2.2f
    private const val HIT_WEIGHT = 1f
    private const val FREE_WEIGHT = 0.3f

    // Nur vom GL-Thread benutzt: wiederverwendete Puffer statt Allokation pro Bild/Pixel.
    private var scratch = FloatArray(0)
    private var doorBuf = FloatArray(0)
    private var windowBuf = FloatArray(0)
    private val m = FloatArray(16)

    /** @return true, wenn ein Tiefenbild verarbeitet wurde. */
    fun collect(
        frame: Frame,
        camera: Camera,
        floorY: Float,
        evidence: WallEvidence,
        segmentation: SegSnapshot? = null,
    ): Boolean {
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

            if (scratch.size < 2 * w * h) scratch = FloatArray(2 * w * h)
            val out = scratch
            var n = 0
            var nDoor = 0
            var nWindow = 0
            if (doorBuf.size < 2 * w * h) {
                doorBuf = FloatArray(2 * w * h)
                windowBuf = FloatArray(2 * w * h)
            }
            pose.toMatrix(m, 0) // spaltenweise 4x4: Kamera -> Welt
            for (v in 0 until h) {
                for (u in 0 until w) {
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
                    val wy = m[1] * lx + m[5] * ly + m[9] * lz + m[13]
                    val height = wy - floorY
                    if (height < MIN_HEIGHT_M || height > MAX_HEIGHT_M) continue
                    val wx = m[0] * lx + m[4] * ly + m[8] * lz + m[12]
                    val wz = m[2] * lx + m[6] * ly + m[10] * lz + m[14]
                    // Möbel (laut KI) sind keine Wand.
                    if (segmentation != null) {
                        val cls = segmentation.classAt(wx, wy, wz)
                        if (cls != null && Seg.isFurniture(cls)) continue
                        if (cls == Seg.DOOR || cls == Seg.WINDOW) {
                            val o = if (cls == Seg.DOOR) doorBuf else windowBuf
                            val k = if (cls == Seg.DOOR) nDoor++ else nWindow++
                            if (2 * k + 1 < o.size) {
                                o[2 * k] = wx
                                o[2 * k + 1] = wz
                            }
                        }
                    }
                    out[2 * n] = wx
                    out[2 * n + 1] = wz
                    n++
                }
            }
            evidence.addPoints(out, n, pose.tx(), pose.tz(), HIT_WEIGHT, FREE_WEIGHT)
            if (nDoor > 0) evidence.addOpeningPoints(doorBuf, minOf(nDoor, doorBuf.size / 2), isDoor = true)
            if (nWindow > 0) evidence.addOpeningPoints(windowBuf, minOf(nWindow, windowBuf.size / 2), isDoor = false)
            return true
        } finally {
            depth.close()
            conf.close()
        }
    }
}
