package app.wlanheatmap.plan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Winkel-Ausrichtung für Grundrisse: Wände, die fast rechtwinklig zu den Hauptachsen stehen,
 * werden exakt ausgerichtet (±7°), fast diagonale auf 45° (±5°). Alles andere – schräge Wände,
 * Erker, Dachschrägen im Grundriss – bleibt im gemessenen Winkel.
 */
object AngleSnap {
    private val RIGHT = Math.toRadians(7.0)
    private val DIAGONAL = Math.toRadians(5.0)

    /** Hauptachse aus Wandwinkeln, gewichtet mit der Wandlänge (Periode 90°). */
    fun dominant(angles: DoubleArray, lengths: DoubleArray): Double {
        var s = 0.0
        var c = 0.0
        for (i in angles.indices) {
            s += lengths[i] * sin(4 * angles[i])
            c += lengths[i] * cos(4 * angles[i])
        }
        return atan2(s, c) / 4
    }

    fun snap(angle: Double, theta0: Double): Double {
        val d90 = offset(angle - theta0, PI / 2)
        if (abs(d90) <= RIGHT) return angle - d90
        val d45 = offset(angle - theta0, PI / 4)
        if (abs(d45) <= DIAGONAL) return angle - d45
        return angle
    }

    /** Abweichung zum nächsten Vielfachen von [step], im Bereich [-step/2, step/2). */
    private fun offset(a: Double, step: Double): Double {
        var d = a % step
        if (d >= step / 2) d -= step
        if (d < -step / 2) d += step
        return d
    }
}
