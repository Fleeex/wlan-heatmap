package app.wlanheatmap.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import app.wlanheatmap.heatmap.Heatmap
import app.wlanheatmap.model.Floor
import app.wlanheatmap.model.PlanMath
import app.wlanheatmap.model.Project
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

enum class ExportFormat(val ext: String, val mime: String, val label: String) {
    PDF("pdf", "application/pdf", "PDF"),
    PNG("png", "image/png", "PNG-Bild"),
    DXF("dxf", "application/dxf", "DXF (CAD)"),
    SVG("svg", "image/svg+xml", "SVG"),
}

/** Schreibt Etagenpläne in Dateien (App-Ordner „exports“) zum Teilen. */
object PlanExporter {
    private val SCALES = intArrayOf(20, 25, 50, 75, 100, 150, 200, 250, 500, 1000)

    fun export(context: Context, project: Project, floor: Floor, format: ExportFormat, withHeatmap: Boolean): File {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "exports").apply { mkdirs() }
        val name = safe("${project.name}-${floor.name}") + "." + format.ext
        val file = File(dir, name)
        val drawing = PlanDrawingBuilder.build(floor)
        val title = "${project.name} · ${floor.name}"
        when (format) {
            ExportFormat.SVG -> file.writeText(VectorExport.svg(drawing, title))
            ExportFormat.DXF -> file.writeText(VectorExport.dxf(drawing))
            ExportFormat.PNG -> png(drawing, floor, title, withHeatmap, file)
            ExportFormat.PDF -> pdf(drawing, floor, project, withHeatmap, file)
        }
        return file
    }

    private fun safe(s: String) = s.map { if (it.isLetterOrDigit() || it == '-' || it == '_' || it == ' ') it else '_' }
        .joinToString("").trim().ifEmpty { "plan" }

    private fun png(d: PlanDrawing, floor: Floor, title: String, heat: Boolean, out: File) {
        val longSide = 2400f
        val margin = 0.8f
        val pxPerM = longSide / max(d.width + 2 * margin, d.height + 2 * margin)
        val header = 90
        val w = ((d.width + 2 * margin) * pxPerM).toInt()
        val h = ((d.height + 2 * margin) * pxPerM).toInt() + header
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(android.graphics.Color.WHITE)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 44f; color = android.graphics.Color.BLACK }
        c.drawText(title + "  ·  " + PlanMath.squareMeters(floor.rooms.sumOf { it.areaM2.toDouble() }.toFloat()), 30f, 60f, p)
        val left = (margin - d.minX) * pxPerM
        val top = header + (margin - d.minZ) * pxPerM
        CanvasPlanRenderer.draw(c, d, left, top, pxPerM, if (heat) floor else null)
        CanvasPlanRenderer.scaleBar(c, 30f, h - 30f, pxPerM)
        out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    /** A4 quer, Normmaßstab (1:20 … 1:1000), Schriftfeld mit Maßstab, Fläche und Datum. */
    private fun pdf(d: PlanDrawing, floor: Floor, project: Project, heat: Boolean, out: File) {
        val pageW = 842
        val pageH = 595
        val margin = 36f
        val footer = 56f
        val availW = pageW - 2 * margin
        val availH = pageH - 2 * margin - footer
        val ptPerMAt1 = 1000f * 72f / 25.4f // Punkte je Meter bei 1:1
        val pad = 0.4f
        val scale = SCALES.firstOrNull { n ->
            val ppm = ptPerMAt1 / n
            (d.width + 2 * pad) * ppm <= availW && (d.height + 2 * pad) * ppm <= availH
        } ?: SCALES.last()
        val ppm = min(ptPerMAt1 / scale, min(availW / (d.width + 2 * pad), availH / (d.height + 2 * pad)))
        val doc = PdfDocument()
        val page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 1).create())
        val c = page.canvas
        val left = margin + (availW - d.width * ppm) / 2 - d.minX * ppm
        val top = margin + (availH - d.height * ppm) / 2 - d.minZ * ppm
        CanvasPlanRenderer.draw(c, d, left, top, ppm, if (heat) floor else null)

        // Schriftfeld
        val by = pageH - margin - footer + 14
        val line = Paint().apply { strokeWidth = 0.8f; style = Paint.Style.STROKE }
        c.drawRect(RectF(margin, by, pageW - margin, pageH - margin), line)
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f }
        val tb = Paint(t).apply { isFakeBoldText = true; textSize = 13f }
        val area = floor.rooms.sumOf { it.areaM2.toDouble() }.toFloat()
        val date = SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY).format(Date())
        c.drawText("${project.name} – ${floor.name}", margin + 8, by + 18, tb)
        c.drawText("Maßstab 1:$scale (A4)   ·   Wohnfläche ${PlanMath.squareMeters(area)}   ·   ${floor.rooms.size} Räume   ·   $date", margin + 8, by + 36, t)
        CanvasPlanRenderer.scaleBar(c, pageW - margin - 120, by + 30, ppm)
        doc.finishPage(page)
        out.outputStream().use { doc.writeTo(it) }
        doc.close()
    }
}

/** Zeichnet eine [PlanDrawing] auf ein Android-Canvas (für PDF und PNG). */
object CanvasPlanRenderer {
    fun draw(c: Canvas, d: PlanDrawing, left: Float, top: Float, pxPerM: Float, heatFloor: Floor?) {
        fun x(v: Float) = left + v * pxPerM
        fun y(v: Float) = top + v * pxPerM
        if (heatFloor != null && heatFloor.samples.isNotEmpty()) {
            val pts = heatFloor.samples.map { it.pos } + heatFloor.rooms.flatMap { it.corners }
            Heatmap.boundsOf(pts)?.let { b ->
                val g = Heatmap.render(heatFloor.samples, b)
                val bmp = Bitmap.createBitmap(g.pixels, g.width, g.height, Bitmap.Config.ARGB_8888)
                c.drawBitmap(bmp, null, RectF(x(b.minX), y(b.minY), x(b.maxX), y(b.maxY)), Paint(Paint.FILTER_BITMAP_FLAG))
                bmp.recycle()
            }
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; style = Paint.Style.STROKE }
        for (l in d.lines) {
            p.color = android.graphics.Color.parseColor(VectorExport.color(l.layer))
            p.strokeWidth = max(0.6f, l.widthM * pxPerM)
            c.drawLine(x(l.a.x), y(l.a.y), x(l.b.x), y(l.b.y), p)
        }
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        for (t in d.texts) {
            tp.color = android.graphics.Color.parseColor(VectorExport.color(t.layer))
            tp.textSize = max(6f, t.sizeM * pxPerM)
            tp.isFakeBoldText = t.layer == Layer.LABEL
            val lines = t.text.split('\n')
            c.save()
            c.rotate(t.angleDeg, x(t.pos.x), y(t.pos.y))
            lines.forEachIndexed { i, s ->
                val dy = (i - (lines.size - 1) / 2f) * tp.textSize * 1.25f + tp.textSize * 0.35f
                c.drawText(s, x(t.pos.x), y(t.pos.y) + dy, tp)
            }
            c.restore()
        }
    }

    /** 1-m-Maßstabsbalken mit Beschriftung. */
    fun scaleBar(c: Canvas, x: Float, y: Float, pxPerM: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = max(1f, pxPerM / 60f) }
        c.drawLine(x, y, x + pxPerM, y, p)
        c.drawLine(x, y - pxPerM / 12, x, y, p)
        c.drawLine(x + pxPerM, y - pxPerM / 12, x + pxPerM, y, p)
        val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = max(9f, pxPerM / 5f); textAlign = Paint.Align.CENTER }
        c.drawText("1 m", x + pxPerM / 2, y - pxPerM / 10, t)
    }
}
