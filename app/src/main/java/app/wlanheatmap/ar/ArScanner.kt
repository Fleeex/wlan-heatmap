package app.wlanheatmap.ar

import android.app.Activity
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.WindowManager
import app.wlanheatmap.model.CornerRay
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import app.wlanheatmap.nn.SegmentationRunner
import app.wlanheatmap.plan.Mat4
import app.wlanheatmap.plan.WallEvidence
import app.wlanheatmap.plan.ViewRays
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Camera
import com.google.ar.core.Config
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

enum class CornerMode { FLOOR, CEILING }

/** Ein Frame-Ergebnis: Kameraposition in der Draufsicht, Ebenen, Status der Sensoren, Raumhöhen. */
data class FrameInfo(
    val tracking: Boolean,
    val position: Vec2?,
    val planeWalls: List<Wall>,
    val depthActive: Boolean,
    val nnActive: Boolean,
    val floorY: Float?,
    val ceilingY: Float?,
    /** true, sobald ARCore eine echte Bodenfläche gefunden hat (sonst ist die Bodenhöhe geschätzt). */
    val floorDetected: Boolean = false,
)

/**
 * Kapselt die ARCore-Session (Kamera + Gyroskop/IMU), rendert das Kamerabild, sammelt Wandpunkte
 * aus dem Tiefenbild und aus der KI-Segmentierung in [evidence].
 * Alle Callbacks laufen auf dem GL-Thread.
 */
class ArScanner(
    private val activity: Activity,
    private val evidence: WallEvidence,
    private val vision: app.wlanheatmap.vision.VisionPipeline? = null,
    private val onFrame: (FrameInfo) -> Unit,
    private val onCorner: (CornerRay?) -> Unit,
    private val onHint: (String?) -> Unit,
) : GLSurfaceView.Renderer {

    /** Wird nachträglich gesetzt, sobald das KI-Modell im Hintergrund geladen ist. */
    @Volatile
    var segmenter: SegmentationRunner? = null
        set(value) {
            if (closed) value?.close() else field = value
        }

    @Volatile
    private var closed = false

    private var session: Session? = null
    private var installRequested = false
    private var viewportChanged = false
    private var viewportWidth = 0
    private var viewportHeight = 0
    private val background = CameraBackground()

    private var depthSupported = false
    private var depthActive = false
    private var lastDepthOkMs = -10_000L
    private var frameCount = 0
    private var floorY: Float? = null
    private var haveFloorPlane = false
    private var ceilingDetectedY: Float? = null
    /** Von Hand gemessene oder eingegebene Deckenhöhe über dem Boden. */
    @Volatile
    private var ceilingManualHeight: Float? = null

    private val pendingCorner = AtomicReference<CornerMode?>(null)
    private val measureCeiling = AtomicBoolean(false)

    /** Gibt eine Fehlermeldung zurück, wenn ARCore nicht gestartet werden kann. */
    fun onResume(): String? {
        try {
            if (session == null) {
                when (ArCoreApk.getInstance().requestInstall(activity, !installRequested)) {
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                        installRequested = true
                        return null
                    }
                    ArCoreApk.InstallStatus.INSTALLED -> Unit
                }
                session = Session(activity).also { s ->
                    depthSupported = s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
                    s.configure(
                        s.config.apply {
                            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                            focusMode = Config.FocusMode.AUTO
                            depthMode = if (depthSupported) Config.DepthMode.AUTOMATIC else Config.DepthMode.DISABLED
                        },
                    )
                }
            }
            session?.resume()
            return null
        } catch (e: CameraNotAvailableException) {
            session = null
            return "Kamera nicht verfügbar: ${e.message}"
        } catch (e: Exception) {
            session = null
            return "ARCore konnte nicht gestartet werden: ${e.message}"
        }
    }

    fun onPause() {
        session?.pause()
    }

    fun close() {
        closed = true
        session?.close()
        session = null
        segmenter?.close()
    }

    /** Peilt mit dem Fadenkreuz eine Boden- oder Deckenecke an; das Ergebnis kommt über [onCorner]. */
    fun requestCorner(mode: CornerMode) {
        pendingCorner.set(mode)
    }

    /** Misst die Deckenhöhe, indem das Fadenkreuz auf die Decke zeigt. */
    /** Deckenhöhe über dem Boden in Metern von Hand setzen. */
    fun setCeilingHeight(heightM: Float) {
        ceilingManualHeight = heightM
        onHint("Deckenhöhe gesetzt: %.2f m".format(heightM))
    }

    fun requestMeasureCeiling() {
        measureCeiling.set(true)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        background.createOnGlThread()
        session?.setCameraTextureName(background.textureId)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        GLES20.glViewport(0, 0, width, height)
        viewportWidth = width
        viewportHeight = height
        viewportChanged = true
    }

    @Suppress("DEPRECATION")
    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        s.setCameraTextureName(background.textureId)
        if (viewportChanged) {
            val rotation = (activity.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.rotation
            s.setDisplayGeometry(rotation, viewportWidth, viewportHeight)
            viewportChanged = false
        }
        try {
            val frame = s.update()
            background.draw(frame)
            val camera = frame.camera
            if (camera.trackingState != TrackingState.TRACKING) {
                onFrame(FrameInfo(false, null, emptyList(), depthActive, segmenter?.active == true, floorY, ceilingY()))
                return
            }
            val pose = camera.pose
            val planes = s.getAllTrackables(Plane::class.java)
            updateFloorHeight(planes, pose.ty())
            floorY?.let { updateCeilingHeight(planes, it) }

            val fy = floorY
            if (fy != null) {
                val fc = frameCount++
                var depthThisFrame = false
                if (depthSupported && fc % 3 == 0) {
                    if (DepthCollector.collect(frame, camera, fy, evidence, segmenter?.snapshot, ceilingY())) {
                        lastDepthOkMs = android.os.SystemClock.elapsedRealtime()
                        depthThisFrame = true
                    }
                    depthActive = android.os.SystemClock.elapsedRealtime() - lastDepthOkMs < 2000
                }
                // Zusätzliche Bildauswertung (Kanten, Schlüsselbilder, KI-Tiefe) etwa 5× pro Sekunde
                val v = vision
                if (v != null && fc % 6 == 0) {
                    val wantMono = depthThisFrame && v.wantsMono
                    FrameGrabber.grab(frame, camera, v.wantsGray, wantMono)?.let { g ->
                        if (g.gray != null && g.grayView != null) v.onGray(g.gray, g.grayView)
                        if (g.mono != null && g.monoView != null) {
                            v.onMono(g.mono, g.monoView, DepthCollector.lastSamples(), fy, ceilingY(), segmenter?.snapshot)
                        }
                    }
                }
                segmenter?.maybeRun(frame, camera, viewportWidth, viewportHeight, fy, ceilingY(), evidence)
            }

            pendingCorner.getAndSet(null)?.let { onCorner(cornerFromRay(camera, it)) }
            if (measureCeiling.getAndSet(false)) measureCeilingHeight(frame)

            val walls = planes.mapNotNull(WallExtractor::segmentFor)
            onFrame(
                FrameInfo(
                    tracking = true,
                    position = Vec2(pose.tx(), pose.tz()),
                    planeWalls = walls,
                    depthActive = depthActive,
                    nnActive = segmenter?.active == true,
                    floorY = floorY,
                    ceilingY = ceilingY(),
                    floorDetected = haveFloorPlane,
                ),
            )
        } catch (_: CameraNotAvailableException) {
            // Kamera wird gerade freigegeben (z. B. beim Pausieren) – Frame überspringen.
        }
    }

    private fun ceilingY(): Float? = ceilingManualHeight?.let { h -> floorY?.plus(h) } ?: ceilingDetectedY

    private fun updateFloorHeight(planes: Collection<Plane>, cameraY: Float) {
        val floors = planes.filter {
            it.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                it.trackingState == TrackingState.TRACKING &&
                it.subsumedBy == null &&
                it.extentX * it.extentZ > 1f &&
                // Boden liegt deutlich unter dem Handy – schließt Flächen auf Kamerahöhe aus
                cameraY - it.centerPose.ty() >= 0.5f
        }.map { it.centerPose.ty() }
        if (floors.isNotEmpty()) {
            floorY = floors.min()
            haveFloorPlane = true
        } else if (!haveFloorPlane && floorY == null) {
            floorY = cameraY - 1.3f // grobe Annahme: Handy auf ~1,3 m Höhe
        }
    }

    /** Größte erkannte nach unten zeigende Fläche in plausibler Höhe = Decke. */
    private fun updateCeilingHeight(planes: Collection<Plane>, floor: Float) {
        val best = planes.filter {
            it.type == Plane.Type.HORIZONTAL_DOWNWARD_FACING &&
                it.trackingState == TrackingState.TRACKING &&
                it.subsumedBy == null &&
                it.extentX * it.extentZ > 1f &&
                (it.centerPose.ty() - floor) in MIN_CEILING_M..MAX_CEILING_M
        }.maxByOrNull { it.extentX * it.extentZ }
        if (best != null) ceilingDetectedY = best.centerPose.ty()
    }

    /** Strahl durch die Bildschirmmitte, geschnitten mit der Boden- bzw. Deckenebene. */
    private fun cornerFromRay(camera: Camera, mode: CornerMode): CornerRay? {
        val planeY = when (mode) {
            CornerMode.FLOOR -> floorY
            CornerMode.CEILING -> ceilingY()
        }
        if (planeY == null) {
            onHint("Deckenhöhe unbekannt – erst „Deckenhöhe“ auf die Decke richten und tippen.")
            return null
        }
        val proj = FloatArray(16)
        val view = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, 0.1f, 100f)
        camera.getViewMatrix(view, 0)
        val viewProj = Mat4.multiply(Mat4.toDouble(proj), Mat4.toDouble(view))
        val ray = ViewRays(viewProj).ray(0.0, 0.0) ?: return null
        val hit = ray.hitHorizontalPlane(planeY.toDouble())
        if (hit == null) {
            onHint(
                if (mode == CornerMode.FLOOR) {
                    "Kein Treffer – Fadenkreuz nach unten auf die Bodenecke richten."
                } else {
                    "Kein Treffer – Fadenkreuz nach oben auf die Deckenecke richten."
                },
            )
        } else {
            onHint(
                if (mode == CornerMode.FLOOR && !haveFloorPlane) {
                    "Boden noch nicht erkannt – Ecke wird nachkorrigiert, sobald er erkannt ist."
                } else {
                    null
                },
            )
        }
        if (hit == null) return null
        return CornerRay(
            ray.ox.toFloat(), ray.oy.toFloat(), ray.oz.toFloat(),
            ray.dx.toFloat(), ray.dy.toFloat(), ray.dz.toFloat(),
            ceiling = mode == CornerMode.CEILING,
        )
    }

    private fun measureCeilingHeight(frame: Frame) {
        val floor = floorY ?: return
        // Nur Treffer auf einer nach unten zeigenden Fläche zählen. Früher wurde auch ein Tiefenpunkt
        // auf der Wand knapp unter der Decke akzeptiert – in echten Scans kam so ~2,0 m statt 2,5 m heraus.
        val hit = frame.hitTest(viewportWidth / 2f, viewportHeight / 2f).firstOrNull {
            val t = it.trackable
            val facesDown = it.hitPose.getTransformedAxis(1, 1f)[1] < -0.8f
            when (t) {
                is Plane -> t.type == Plane.Type.HORIZONTAL_DOWNWARD_FACING && t.isPoseInPolygon(it.hitPose)
                is DepthPoint -> facesDown
                is Point -> t.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL && facesDown
                else -> false
            }
        }
        val y = hit?.hitPose?.ty()
        if (y != null && (y - floor) in MIN_CEILING_M..MAX_CEILING_M) {
            ceilingManualHeight = y - floor
            onHint("Deckenhöhe gemessen: %.2f m".format(y - floor))
        } else {
            onHint("Decke nicht sicher erkannt – Handy steil nach oben auf eine freie Deckenfläche (nicht die Wand) richten oder die Höhe eingeben.")
        }
    }

    private companion object {
        const val MIN_CEILING_M = 2.1f
        const val MAX_CEILING_M = 6f
    }
}
