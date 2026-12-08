package app.wlanheatmap.export

import java.util.Locale

/** SVG- und DXF-Ausgabe einer [PlanDrawing]. Reines Kotlin, ohne Android. */
object VectorExport {
    private const val MARGIN_M = 0.6f

    /** SVG in Zentimetern (1 Einheit = 1 cm), mit Titel und Maßstabsbalken. */
    fun svg(d: PlanDrawing, title: String): String {
        val x0 = d.minX - MARGIN_M
        val z0 = d.minZ - MARGIN_M
        val w = d.width + 2 * MARGIN_M
        val h = d.height + 2 * MARGIN_M + 0.6f
        fun c(v: Float) = String.format(Locale.US, "%.1f", v * 100)
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?>""").append('\n')
        sb.append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${c(w)} ${c(h)}" width="${c(w)}mm" height="${c(h)}mm">""").append('\n')
        sb.append("<title>").append(esc(title)).append("</title>\n")
        sb.append("""<rect width="100%" height="100%" fill="white"/>""").append('\n')
        for (layer in Layer.entries) {
            val ls = d.lines.filter { it.layer == layer }
            if (ls.isEmpty()) continue
            sb.append("""<g id="${layer.dxfName}" stroke="${color(layer)}" stroke-linecap="round" fill="none">""").append('\n')
            for (l in ls) {
                sb.append("""<line x1="${c(l.a.x - x0)}" y1="${c(l.a.y - z0)}" x2="${c(l.b.x - x0)}" y2="${c(l.b.y - z0)}" stroke-width="${c(l.widthM)}"/>""").append('\n')
            }
            sb.append("</g>\n")
        }
        sb.append("""<g font-family="sans-serif" text-anchor="middle">""").append('\n')
        for (t in d.texts) {
            val lines = t.text.split('\n')
            val x = c(t.pos.x - x0)
            val y = t.pos.y - z0
            lines.forEachIndexed { i, line ->
                val dy = (i - (lines.size - 1) / 2f) * t.sizeM * 1.25f + t.sizeM * 0.35f
                sb.append("""<text x="$x" y="${c(y + dy)}" font-size="${c(t.sizeM)}" fill="${color(t.layer)}" transform="rotate(${String.format(Locale.US, "%.1f", t.angleDeg)} $x ${c(y)})">""")
                    .append(esc(line)).append("</text>\n")
            }
        }
        sb.append("</g>\n")
        // Maßstabsbalken 1 m unten links
        val by = h - 0.3f
        sb.append("""<line x1="${c(MARGIN_M)}" y1="${c(by)}" x2="${c(MARGIN_M + 1f)}" y2="${c(by)}" stroke="black" stroke-width="3"/>""").append('\n')
        sb.append("""<text x="${c(MARGIN_M + 0.5f)}" y="${c(by - 0.08f)}" font-size="12" font-family="sans-serif" text-anchor="middle">1 m</text>""").append('\n')
        sb.append("""<text x="${c(MARGIN_M + 1.2f)}" y="${c(by + 0.05f)}" font-size="14" font-family="sans-serif">${esc(title)}</text>""").append('\n')
        sb.append("</svg>\n")
        return sb.toString()
    }

    /** DXF (AutoCAD R12, ASCII), Einheit Meter, y = −z (CAD-Konvention: y nach oben). */
    fun dxf(d: PlanDrawing): String {
        val sb = StringBuilder()
        fun g(code: Int, v: Any) {
            sb.append(code).append('\n').append(if (v is Float) String.format(Locale.US, "%.4f", v) else v.toString()).append('\n')
        }
        g(0, "SECTION"); g(2, "HEADER")
        g(9, "\$ACADVER"); g(1, "AC1009")
        g(9, "\$INSUNITS"); g(70, 6)
        g(0, "ENDSEC")
        g(0, "SECTION"); g(2, "TABLES")
        g(0, "TABLE"); g(2, "LAYER"); g(70, Layer.entries.size)
        for (l in Layer.entries) {
            g(0, "LAYER"); g(2, l.dxfName); g(70, 0); g(62, l.dxfColor); g(6, "CONTINUOUS")
        }
        g(0, "ENDTAB")
        g(0, "ENDSEC")
        g(0, "SECTION"); g(2, "ENTITIES")
        for (l in d.lines) {
            g(0, "LINE"); g(8, l.layer.dxfName)
            g(10, l.a.x); g(20, -l.a.y); g(30, 0f)
            g(11, l.b.x); g(21, -l.b.y); g(31, 0f)
        }
        for (t in d.texts) {
            t.text.split('\n').forEachIndexed { i, line ->
                val y = -t.pos.y - i * t.sizeM * 1.3f
                g(0, "TEXT"); g(8, t.layer.dxfName)
                g(10, t.pos.x); g(20, y); g(30, 0f)
                g(40, t.sizeM); g(1, asciiSafe(line)); g(50, -t.angleDeg)
                g(72, 1); g(73, 2)
                g(11, t.pos.x); g(21, y); g(31, 0f)
            }
        }
        g(0, "ENDSEC")
        g(0, "EOF")
        return sb.toString()
    }

    fun color(l: Layer) = when (l) {
        Layer.WALL -> "#111111"
        Layer.AUTO_WALL -> "#888888"
        Layer.DOOR -> "#2e7d32"
        Layer.WINDOW -> "#1565c0"
        Layer.DIMENSION -> "#c62828"
        Layer.LABEL -> "#333333"
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    /** R12 kennt kein UTF-8: Umlaute umschreiben, m² als m2. */
    private fun asciiSafe(s: String) = s.replace("ä", "ae").replace("ö", "oe").replace("ü", "ue")
        .replace("Ä", "Ae").replace("Ö", "Oe").replace("Ü", "Ue").replace("ß", "ss").replace("²", "2")
        .filter { it.code in 32..126 }
}
