package app.wlanheatmap.export

import app.wlanheatmap.model.Floor
import app.wlanheatmap.model.Opening
import app.wlanheatmap.model.OpeningType
import app.wlanheatmap.model.Room
import app.wlanheatmap.model.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VectorExportTest {
    private val floor = Floor(
        id = "f",
        name = "EG",
        rooms = listOf(Room("r", "Küche", listOf(Vec2(0f, 0f), Vec2(4f, 0f), Vec2(4f, 3f), Vec2(0f, 3f)))),
        openings = listOf(
            Opening("d", OpeningType.DOOR, Vec2(1f, 0f), Vec2(1.9f, 0f)),
            Opening("w", OpeningType.WINDOW, Vec2(4f, 1f), Vec2(4f, 2.2f)),
        ),
    )

    @Test
    fun drawingContainsWallsDimensionsAndArea() {
        val d = PlanDrawingBuilder.build(floor)
        assertEquals(4, d.lines.count { it.layer == Layer.WALL })
        assertTrue(d.lines.any { it.layer == Layer.DOOR })
        assertEquals(5, d.lines.count { it.layer == Layer.WINDOW })
        val texts = d.texts.map { it.text }
        assertTrue(texts.contains("4,00 m"))
        assertTrue(texts.contains("3,00 m"))
        assertTrue(texts.any { it.startsWith("Küche") && it.endsWith("12,0 m²") })
        assertTrue(texts.contains("0,90 m"))
    }

    @Test
    fun dxfIsWellFormed() {
        val dxf = VectorExport.dxf(PlanDrawingBuilder.build(floor))
        assertEquals("EOF", dxf.trimEnd().lines().last())
        // Gruppen-Code/Wert-Paare: gerade Anzahl Zeilen
        assertEquals(0, dxf.trimEnd('\n').split('\n').size % 2)
        assertTrue(dxf.contains("WAENDE"))
        assertTrue(dxf.contains("Kueche"))
        assertTrue(dxf.contains("12,0 m2"))
        assertEquals(dxf.split("\nLINE\n").size - 1, PlanDrawingBuilder.build(floor).lines.size)
    }

    @Test
    fun svgIsWellFormedAndEscaped() {
        val svg = VectorExport.svg(PlanDrawingBuilder.build(floor), "Haus <1>")
        assertTrue(svg.startsWith("<?xml"))
        assertTrue(svg.trimEnd().endsWith("</svg>"))
        assertTrue(svg.contains("Haus &lt;1&gt;"))
        assertEquals(svg.split("<g ").size - 1, svg.split("</g>").size - 1)
    }

    @Test
    fun textAngleIsAlwaysReadable() {
        val a = PlanDrawingBuilder.readableAngle(Vec2(4f, 0f), Vec2(0f, 0f))
        assertEquals(0f, a, 1e-4f)
        val b = PlanDrawingBuilder.readableAngle(Vec2(0f, 3f), Vec2(0f, 0f))
        assertTrue(b in -90f..90f)
    }
}
