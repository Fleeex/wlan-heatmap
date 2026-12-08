package app.wlanheatmap.ar

import app.wlanheatmap.model.Vec2
import app.wlanheatmap.model.Wall
import com.google.ar.core.Plane
import com.google.ar.core.TrackingState
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Macht aus erkannten vertikalen ARCore-Ebenen Wandstrecken im Grundriss.
 * ARCore fusioniert Kamerabild und Gyroskop/Beschleunigungssensor (visuell-inertiale Odometrie);
 * die Ebenen liegen daher bereits im selben Koordinatensystem wie die Kamera-Pose.
 */
object WallExtractor {
    private const val MIN_LENGTH_M = 0.4f

    fun segmentFor(plane: Plane): Wall? {
        if (plane.type != Plane.Type.VERTICAL) return null
        if (plane.trackingState != TrackingState.TRACKING) return null
        if (plane.subsumedBy != null) return null

        val pose = plane.centerPose
        val axisX = pose.getTransformedAxis(0, 1f)
        val axisZ = pose.getTransformedAxis(2, 1f)
        // Die Achse, die flacher zum Boden liegt, läuft entlang der Wand.
        val useX = abs(axisX[1]) < abs(axisZ[1])
        val axis = if (useX) axisX else axisZ
        val length = if (useX) plane.extentX else plane.extentZ
        if (length < MIN_LENGTH_M) return null

        val norm = hypot(axis[0], axis[2])
        if (norm < 0.1f) return null
        val dx = axis[0] / norm * length / 2f
        val dz = axis[2] / norm * length / 2f
        val cx = pose.tx()
        val cz = pose.tz()
        return Wall(Vec2(cx - dx, cz - dz), Vec2(cx + dx, cz + dz))
    }
}
