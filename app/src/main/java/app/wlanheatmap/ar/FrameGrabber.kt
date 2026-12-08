package app.wlanheatmap.ar

import app.wlanheatmap.vision.GrayImage
import app.wlanheatmap.vision.MonoDepthRunner
import app.wlanheatmap.vision.PinholeView
import com.google.ar.core.Camera
import com.google.ar.core.Frame
import com.google.ar.core.exceptions.NotYetAvailableException

/**
 * Holt das Kamerabild (Sensor-Ausrichtung, passend zu camera.pose und imageIntrinsics) und baut daraus
 * ein Graustufenbild für Kanten/Stereo und die RGB-Eingabe der KI-Tiefe. Läuft auf dem GL-Thread,
 * deshalb klein gehalten (320×240 bzw. 252×182).
 */
object FrameGrabber {
    const val GRAY_W = 320
    const val GRAY_H = 240
    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    class Grab(val gray: GrayImage?, val grayView: PinholeView?, val mono: FloatArray?, val monoView: PinholeView?)

    fun grab(frame: Frame, camera: Camera, wantGray: Boolean, wantMono: Boolean): Grab? {
        if (!wantGray && !wantMono) return null
        val image = try {
            frame.acquireCameraImage()
        } catch (_: NotYetAvailableException) {
            return null
        } catch (_: Exception) {
            return null
        }
        try {
            val iw = image.width
            val ih = image.height
            val intr = camera.imageIntrinsics
            val dims = intr.imageDimensions
            val m = FloatArray(16)
            camera.pose.toMatrix(m, 0)
            val fx = intr.focalLength[0] * iw / dims[0]
            val fy = intr.focalLength[1] * ih / dims[1]
            val cx = intr.principalPoint[0] * iw / dims[0]
            val cy = intr.principalPoint[1] * ih / dims[1]
            val yP = image.planes[0]
            val yBuf = yP.buffer
            var gray: GrayImage? = null
            var grayView: PinholeView? = null
            if (wantGray) {
                val px = ByteArray(GRAY_W * GRAY_H)
                for (y in 0 until GRAY_H) {
                    val sy = (y + 0.5f) * ih / GRAY_H
                    val row = sy.toInt().coerceIn(0, ih - 1) * yP.rowStride
                    for (x in 0 until GRAY_W) {
                        val sx = ((x + 0.5f) * iw / GRAY_W).toInt().coerceIn(0, iw - 1)
                        px[y * GRAY_W + x] = yBuf.get(row + sx * yP.pixelStride)
                    }
                }
                gray = GrayImage(GRAY_W, GRAY_H, px)
                val sx = GRAY_W.toFloat() / iw
                val sy = GRAY_H.toFloat() / ih
                grayView = PinholeView(fx * sx, fy * sy, cx * sx, cy * sy, m)
            }
            var mono: FloatArray? = null
            var monoView: PinholeView? = null
            if (wantMono) {
                val mw = MonoDepthRunner.WIDTH
                val mh = MonoDepthRunner.HEIGHT
                val uP = image.planes[1]
                val vP = image.planes[2]
                val uBuf = uP.buffer
                val vBuf = vP.buffer
                val plane = mw * mh
                val out = FloatArray(3 * plane)
                for (y in 0 until mh) {
                    val iy = ((y + 0.5f) * ih / mh).toInt().coerceIn(0, ih - 1)
                    for (x in 0 until mw) {
                        val ix = ((x + 0.5f) * iw / mw).toInt().coerceIn(0, iw - 1)
                        val yy = yBuf.get(iy * yP.rowStride + ix * yP.pixelStride).toInt() and 0xFF
                        val cu = (uBuf.get((iy / 2) * uP.rowStride + (ix / 2) * uP.pixelStride).toInt() and 0xFF) - 128
                        val cv = (vBuf.get((iy / 2) * vP.rowStride + (ix / 2) * vP.pixelStride).toInt() and 0xFF) - 128
                        val r = (yy + 1.402f * cv).coerceIn(0f, 255f) / 255f
                        val g = (yy - 0.344f * cu - 0.714f * cv).coerceIn(0f, 255f) / 255f
                        val b = (yy + 1.772f * cu).coerceIn(0f, 255f) / 255f
                        val i = y * mw + x
                        out[i] = (r - MEAN[0]) / STD[0]
                        out[plane + i] = (g - MEAN[1]) / STD[1]
                        out[2 * plane + i] = (b - MEAN[2]) / STD[2]
                    }
                }
                mono = out
                val sx = mw.toFloat() / iw
                val sy = mh.toFloat() / ih
                monoView = PinholeView(fx * sx, fy * sy, cx * sx, cy * sy, m)
            }
            return Grab(gray, grayView, mono, monoView)
        } finally {
            image.close()
        }
    }
}
