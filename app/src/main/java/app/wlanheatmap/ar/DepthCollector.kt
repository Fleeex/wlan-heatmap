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

            val out = FloatArray(2 * w * h)
            var n = 0
            val local = FloatArray(3)
            for (v in 0 until h) {
                for (u in 0 until w) {
                    val mm = dBuf.get(v * dRow + u * dPix).toInt() and 0xFFFF
                    if (mm == 0) continue
                    val d = mm / 1000f
                    if (d < MIN_DEPTH_M || d > MAX_DEPTH_M) continue
                    val c = cBuf.get(v * cRow + u * cPix).toInt() and 0xFF
                    if (c < MIN_CONFIDENCE) continue
                    // Kamerakoordinaten (OpenGL: +X rechts, +Y oben, -Z nach vorn)
                    local[0] = (u - cx) / fx * d
                    local[1] = -(v - cy) / fy * d
                    local[2] = -d
                    val world = pose.transformPoint(local)
                    val height = world[1] - floorY
                    if (height < MIN_HEIGHT_M || height > MAX_HEIGHT_M) continue
                    // Möbel (laut KI) sind keine Wand.
                    if (segmentation != null) {
                        val cls = segmentation.classAt(world[0], world[1], world[2])
                        if (cls != null && Seg.isFurniture(cls)) continue
                    }
                    out[2 * n] = world[0]
                    out[2 * n + 1] = world[2]
                    n++
                }
            }
            evidence.addPoints(out, n, pose.tx(), pose.tz(), HIT_WEIGHT, FREE_WEIGHT)
            return true
        } finally {
            depth.close()
            conf.close()
        }
    }
}
