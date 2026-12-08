package app.wlanheatmap.plan

import app.wlanheatmap.model.Vec2
import kotlin.math.floor

/** Zählt, wie oft in einer Rasterzelle (Draufsicht) ein Wandpunkt gemessen wurde. Thread-sicher. */
class OccupancyGrid(private val cellM: Float = 0.05f) {
    private val counts = HashMap<Long, Int>()

    @Volatile
    var version = 0
        private set

    /** [xz] enthält Paare (x, z) in Metern. */
    @Synchronized
    fun addBatch(xz: FloatArray, pairCount: Int) {
        for (i in 0 until pairCount) {
            val ix = floor(xz[2 * i] / cellM).toInt()
            val iz = floor(xz[2 * i + 1] / cellM).toInt()
            val key = (ix.toLong() shl 32) or (iz.toLong() and 0xFFFFFFFFL)
            counts[key] = minOf(MAX_COUNT, (counts[key] ?: 0) + 1)
        }
        version++
    }

    /** Mittelpunkte aller Zellen mit mindestens [minHits] Treffern. */
    @Synchronized
    fun points(minHits: Int = 3): List<Vec2> =
        counts.entries.filter { it.value >= minHits }.map {
            val ix = (it.key shr 32).toInt()
            val iz = it.key.toInt()
            Vec2((ix + 0.5f) * cellM, (iz + 0.5f) * cellM)
        }

    @Synchronized
    fun clear() {
        counts.clear()
        version++
    }

    private companion object {
        const val MAX_COUNT = 30
    }
}
