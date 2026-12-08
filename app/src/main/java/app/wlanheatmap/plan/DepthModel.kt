package app.wlanheatmap.plan

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Mathematisches Modell der Tiefenmessung.
 *
 * Messfehler: Ohne Tiefensensor schätzt ARCore die Tiefe per Triangulation aus der Kamerabewegung.
 * Der Fehler wächst dabei etwa quadratisch mit der Entfernung (σ ≈ 1 cm + 1,2 cm · d²).
 * Jeder Punkt wird mit 1/σ² gewichtet (inverse Varianz, relativ zu 2 m) und mit der ARCore-Konfidenz.
 *
 * Normalen: Aus benachbarten Tiefenpixeln wird die Flächenausrichtung berechnet.
 * Wände sind senkrecht – Decke, Boden, Tisch- und Bettflächen fallen so heraus.
 */
object DepthModel {
    private const val SIGMA0_M = 0.01f
    private const val SIGMA_K = 0.012f
    private val SIGMA_REF = sigmaM(2f)
    private const val MAX_WEIGHT = 3f

    /** Wand-Kriterium: Anteil der senkrechten Normalkomponente höchstens 0,35 (≈ ±20° von der Senkrechten). */
    const val MAX_VERTICAL_NORMAL = 0.35f

    fun sigmaM(depthM: Float) = SIGMA0_M + SIGMA_K * depthM * depthM

    /** Gewicht eines Punkts: Konfidenz (0..255) × inverse Varianz, auf [0, 3] begrenzt. */
    fun weight(depthM: Float, confidence: Int): Float {
        val s = sigmaM(depthM)
        val iv = (SIGMA_REF / s) * (SIGMA_REF / s)
        return min(MAX_WEIGHT, (confidence / 255f) * iv)
    }

    /**
     * |n_y| / |n| der Flächennormalen aus vier Nachbarpunkten (links, rechts, oben, unten; Weltkoordinaten).
     * Kleine Werte = senkrechte Fläche. Gibt null zurück, wenn die Punkte entartet sind.
     */
    fun verticalComponent(
        lx: Float, ly: Float, lz: Float,
        rx: Float, ry: Float, rz: Float,
        ux: Float, uy: Float, uz: Float,
        dx: Float, dy: Float, dz: Float,
    ): Float? {
        val ax = rx - lx
        val ay = ry - ly
        val az = rz - lz
        val bx = dx - ux
        val by = dy - uy
        val bz = dz - uz
        val nx = ay * bz - az * by
        val ny = az * bx - ax * bz
        val nz = ax * by - ay * bx
        val len = sqrt(nx * nx + ny * ny + nz * nz)
        if (len < 1e-9f) return null
        return abs(ny) / len
    }

    /** Sprung in der Tiefe zwischen Nachbarn (Kante, Hintergrund) – dort ist die Normale unbrauchbar. */
    fun isDiscontinuous(d: Float, other: Float) = abs(d - other) > 0.08f * d + 0.02f

    /**
     * Wandwahrscheinlichkeit einer Zelle als Beta-Bernoulli-Posterior: Treffer sprechen für „belegt“,
     * Durchgänge (λ-gewichtet) für „frei“; der Prior (α, β) nimmt an, dass die meisten Zellen frei sind.
     */
    fun occupancy(hits: Float, free: Float, lambda: Float = 0.3f, alpha: Float = 0.5f, beta: Float = 1f): Float =
        (hits + alpha) / (hits + lambda * free + alpha + beta)

    /** Anteil der Möbel-Beobachtungen unter allen eingestuften Beobachtungen einer Zelle. */
    fun furnitureShare(furniture: Float, wallSem: Float): Float {
        val total = furniture + wallSem
        return if (total < 1e-6f) 0f else furniture / total
    }
}
