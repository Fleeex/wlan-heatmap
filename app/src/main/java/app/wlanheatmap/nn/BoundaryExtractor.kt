package app.wlanheatmap.nn

/** Klassen-IDs des ADE20K-Modells (SegFormer, 150 Klassen). Nur die verifizierten IDs 0–20. */
object Seg {
    const val WALL = 0
    const val BUILDING = 1
    const val FLOOR = 3
    const val CEILING = 5
    const val WINDOW = 8
    const val DOOR = 14
    const val CURTAIN = 18

    /** Bett, Schrank, Person, Tisch, Pflanze, Stuhl – deren Tiefenpunkte sind keine Wand. */
    private val FURNITURE = setOf(7, 10, 12, 15, 17, 19)

    fun isWallish(c: Int) = c == WALL || c == BUILDING || c == WINDOW || c == DOOR || c == CURTAIN
    fun isFurniture(c: Int) = c in FURNITURE
}

/** Kantenpunkt im Klassenraster (Rasterkoordinaten, Ursprung oben links). */
data class EdgePoint(val gx: Float, val gy: Float, val onCeiling: Boolean)

/**
 * Sucht Übergänge Wand↔Boden und Wand↔Decke im Klassenbild. Möbel zwischen Boden und Wand
 * (Boden→Stuhl statt Boden→Wand) erzeugen keinen Punkt – verdeckte Wandfüße werden so ignoriert.
 */
object BoundaryExtractor {
    private const val MIN_RUN = 3
    private const val MIN_WALL_VOTES = 2

    fun extract(classes: ByteArray, w: Int, h: Int): List<EdgePoint> {
        fun at(x: Int, y: Int): Int = if (x in 0 until w && y in 0 until h) classes[y * w + x].toInt() and 0xFF else -1

        val out = ArrayList<EdgePoint>()
        for (x in 0 until w) {
            for (y in 0 until h) {
                // Oberkante einer Bodenfläche mit Wand darüber
                if (at(x, y) == Seg.FLOOR && at(x, y - 1) != Seg.FLOOR &&
                    (0 until MIN_RUN).all { at(x, y + it) == Seg.FLOOR } &&
                    (1..3).count { Seg.isWallish(at(x, y - it)) } >= MIN_WALL_VOTES
                ) {
                    out += EdgePoint(x + 0.5f, y.toFloat(), onCeiling = false)
                }
                // Unterkante einer Deckenfläche mit Wand darunter
                if (at(x, y) == Seg.CEILING && at(x, y + 1) != Seg.CEILING &&
                    (0 until MIN_RUN).all { at(x, y - it) == Seg.CEILING } &&
                    (1..3).count { Seg.isWallish(at(x, y + it)) } >= MIN_WALL_VOTES
                ) {
                    out += EdgePoint(x + 0.5f, (y + 1).toFloat(), onCeiling = true)
                }
            }
        }
        return out
    }
}
