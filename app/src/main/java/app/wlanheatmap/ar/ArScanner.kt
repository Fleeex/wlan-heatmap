package app.wlanheatmap.ar

import android.app.Activity
import android.content.Context
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.view.WindowManager
import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Plane
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Ein Frame-Ergebnis: Kameraposition in der Draufsicht plus alle bisher erkannten Wände. */
data class FrameInfo(
    val tracking: Boolean,
    val position: Vec2?,
    val walls: List<Wall>,
)

/**
 * Kapselt die ARCore-Session (Kamera + Gyroskop/IMU) und rendert das Kamerabild.
 * [onFrame] wird auf dem GL-Thread aufgerufen.
 */
class ArScanner(
    private val activity: Activity,
    private val onFrame: (FrameInfo) -> Unit,
) : GLSurfaceView.Renderer {

    private var session: Session? = null
    private var installRequested = false
    private var viewportChanged = false
    private var viewportWidth = 0
    private var viewportHeight = 0
    private val background = CameraBackground()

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
                    s.configure(
                        s.config.apply {
                            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                            focusMode = Config.FocusMode.AUTO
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
                onFrame(FrameInfo(false, null, emptyList()))
                return
            }
            val pose = camera.pose
            val walls = s.getAllTrackables(Plane::class.java).mapNotNull(WallExtractor::segmentFor)
            onFrame(FrameInfo(true, Vec2(pose.tx(), pose.tz()), walls))
        } catch (_: CameraNotAvailableException) {
            // Kamera wird gerade freigegeben (z. B. beim Pausieren) – Frame überspringen.
        }
    }
}
