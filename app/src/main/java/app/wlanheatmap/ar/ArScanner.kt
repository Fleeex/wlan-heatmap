package app.wlanheatmap.ar

import android.app.Activity
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.WindowManager
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import app.wlanheatmap.plan.OccupancyGrid
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.DepthPoint
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Ein Frame-Ergebnis: Kameraposition in der Draufsicht plus erkannte Wandebenen. */
data class FrameInfo(
    val tracking: Boolean,
    val position: Vec2?,
    val planeWalls: List<Wall>,
    val depthActive: Boolean,
)

/**
 * Kapselt die ARCore-Session (Kamera + Gyroskop/IMU), rendert das Kamerabild und sammelt
 * Wandpunkte aus dem Tiefenbild in [grid]. [onFrame] und [onHit] laufen auf dem GL-Thread.
 */
class ArScanner(
    private val activity: Activity,
    private val grid: OccupancyGrid,
    private val onFrame: (FrameInfo) -> Unit,
    private val onHit: (Vec2?) -> Unit,
) : GLSurfaceView.Renderer {

    private var session: Session? = null
    private var installRequested = false
    private var viewportChanged = false
    private var viewportWidth = 0
    private var viewportHeight = 0
    private val background = CameraBackground()

    private var depthSupported = false
    private var depthActive = false
    private var frameCount = 0
    private var floorY: Float? = null
    private var haveFloorPlane = false
    private val hitRequested = AtomicBoolean(false)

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
        session?.close()
        session = null
    }

    /** Peilt die Bildschirmmitte an; das Ergebnis kommt über [onHit]. */
    fun requestCornerHit() {
        hitRequested.set(true)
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
                onFrame(FrameInfo(false, null, emptyList(), depthActive))
                return
            }
            val pose = camera.pose
            val planes = s.getAllTrackables(Plane::class.java)
            updateFloorHeight(planes, pose.ty())

            if (depthSupported && frameCount++ % 3 == 0) {
                // Ohne erkannten Boden nur mit grober Schätzung arbeiten, bis eine Bodenebene da ist.
                val fy = floorY
                if (fy != null) depthActive = DepthCollector.collect(frame, camera, fy, grid)
            }

            if (hitRequested.getAndSet(false)) {
                onHit(hitCenter(frame))
            }

            val walls = planes.mapNotNull(WallExtractor::segmentFor)
            onFrame(FrameInfo(true, Vec2(pose.tx(), pose.tz()), walls, depthActive))
        } catch (_: CameraNotAvailableException) {
            // Kamera wird gerade freigegeben (z. B. beim Pausieren) – Frame überspringen.
        }
    }

    private fun updateFloorHeight(planes: Collection<Plane>, cameraY: Float) {
        val floors = planes.filter {
            it.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                it.trackingState == TrackingState.TRACKING &&
                it.subsumedBy == null &&
                it.extentX * it.extentZ > 1f
        }.map { it.centerPose.ty() }
        if (floors.isNotEmpty()) {
            floorY = floors.min()
            haveFloorPlane = true
        } else if (!haveFloorPlane && floorY == null) {
            floorY = cameraY - 1.3f // grobe Annahme: Handy auf ~1,3 m Höhe
        }
    }

    private fun hitCenter(frame: com.google.ar.core.Frame): Vec2? {
        val results = frame.hitTest(viewportWidth / 2f, viewportHeight / 2f)
        val hit = results.firstOrNull {
            val t = it.trackable
            (t is Plane && t.isPoseInPolygon(it.hitPose)) || t is Point || t is DepthPoint
        } ?: return null
        return Vec2(hit.hitPose.tx(), hit.hitPose.tz())
    }
}
