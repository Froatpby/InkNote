package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import com.inknote.app.App
import com.inknote.app.data.NotebookSerializer
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import com.inknote.app.model.Template
import com.inknote.app.model.TextItem
import java.io.File
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.StrokeTip
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdditionalPenRenderingTest {
    private fun image(draw: (Canvas) -> Unit) = Bitmap.createBitmap(240, 180, Bitmap.Config.ARGB_8888)
        .also { draw(Canvas(it)) }

    private fun render(s: Stroke, minimum: Float = 0f, export: Boolean = false) = image {
        PageRenderer.drawStroke(it, s, forExport = export, minInkWidth = minimum)
    }

    private fun Bitmap.ink(x: Int, y: Int) = Color.alpha(getPixel(x, y)) >= 128

    @Test fun brushHasWidePressureRangeAndTapersEvenAtSteadyPressure() {
        for (i in 0..100) {
            val p = i / 100f
            val width = StrokeBuilder.radius(StrokeKind.BRUSH, 2f, p)
            assertEquals(p, StrokeBuilder.pressureForWidth(StrokeKind.BRUSH, width), .0001f)
        }
        assertTrue(StrokeBuilder.radius(StrokeKind.BRUSH, 2f, .15f) <
            StrokeBuilder.radius(StrokeKind.PEN, 2f, .15f) * .6f)
        val points = FloatArray(41 * 3) { i ->
            when (i % 3) { 0 -> 20f + i / 3 * 5f; 1 -> 90f; else -> 1f }
        }
        val stroke = Stroke(StrokeKind.BRUSH, Color.BLACK, 20f, points)
        stroke.meta = StrokeTip(50, 100).metadata
        val bitmap = render(stroke)
        fun thickness(x: Int) = (0 until bitmap.height).count { y -> bitmap.ink(x, y) }
        assertTrue(thickness(20) in 8..14)
        assertEquals(20, thickness(120))
        assertTrue(thickness(200) in 8..16)
        assertTrue(thickness(219) in 1..4)
    }

    @Test fun fastBrushFlickRetainsItsTipEvenWithOnlyDownAndUpSamples() {
        val points = floatArrayOf(15f, 90f, .8f, 220f, 90f, .8f)
        val s = Stroke(StrokeKind.BRUSH, Color.BLACK, 20f, points)
        s.meta = PenFeel(StrokeKind.BRUSH).tip.metadata
        val bitmap = render(s)
        fun thickness(x: Int) = (0 until bitmap.height).count { y -> bitmap.ink(x, y) }
        assertTrue(thickness(15) in 4..10)
        assertTrue(thickness(125) in 14..18)
        assertTrue(thickness(219) in 1..4)
        assertTrue(bitmap.sameAs(render(s, export = true)))
        assertEquals(2, s.count)
    }

    @Test fun chiselSweepsTheSameTiltedEllipseAcrossDirectionsAndPressures() {
        fun chisel(vararg points: Float) = Stroke(StrokeKind.CHISEL, Color.BLACK, 20f, points)
        fun coverage(b: Bitmap) = (0 until b.width).sumOf { x ->
            (0 until b.height).count { y -> b.ink(x, y) }
        }
        val fine = chisel(50f, 130f, .1f, 190f, 50f, 1f)
        val broad = chisel(80f, 20f, .1f, 160f, 160f, 1f)
        val original = render(fine)
        assertTrue(coverage(render(broad)) > 3 * coverage(original))
        assertTrue(original.sameAs(render(chisel(50f, 130f, 1f, 190f, 50f, .1f))))
        assertTrue(coverage(render(fine, minimum = 9f)) > coverage(original))
        assertTrue(original.sameAs(render(fine)))
        val dot = render(chisel(120f, 90f, .5f))
        assertTrue(dot.ink(126, 86))
        assertFalse(dot.ink(126, 94))
    }

    @Test fun dashedInkKeepsRoundCapsVisibleGapsAndShortMarksWithoutChangingOtherPens() {
        fun line(kind: StrokeKind, end: Float) = Stroke(kind, Color.BLACK, 4f,
            floatArrayOf(10f, 90f, .1f, end, 90f, .9f))
        val dashed = render(line(StrokeKind.DASHED, 220f))
        assertTrue(dashed.ink(9, 90))
        assertTrue(dashed.ink(22, 90))
        assertFalse(dashed.ink(27, 90))
        assertTrue(dashed.ink(35, 90))
        assertTrue(render(line(StrokeKind.DASHED, 13f)).ink(12, 90))
        val solid = render(line(StrokeKind.BALLPOINT, 220f))
        assertTrue((10..219).all { solid.ink(it, 90) })
    }

    @Test fun penSamplerLooksTheSameAfterSavingAndExport() {
        val page = Page(template = Template.BLANK, width = 720f, height = 318f)
        val kinds = listOf(StrokeKind.BRUSH, StrokeKind.CHISEL, StrokeKind.DASHED)
        val colors = listOf(0xFF1A2C3F.toInt(), 0xFF11726C.toInt(), 0xFF325FC2.toInt())
        val hints = listOf("轻重与收锋", "随方向变粗细", "等距辅助线")
        for ((row, kind) in kinds.withIndex()) {
            val y = 55f + row * 104f
            val color = colors[row]
            val width = listOf(13f, 10f, 2.5f)[row]
            page.items.add(TextItem(kind.label, 34f, y - 24f, 118f, 20f, color))
            page.items.add(TextItem(hints[row], 34f, y + 6f, 118f, 12f, 0xFF56677C.toInt()))
            fun line(points: FloatArray) {
                page.items.add(Stroke(kind, color, width, points).apply { meta = PenFeel(kind).tip.metadata })
            }
            val pts = FloatArray(301 * 3)
            for (i in 0..300) {
                val t = i / 300.0
                val angle = (t * 6 - .45) * PI
                pts[3*i] = (166 + 314 * t + 8 * cos(angle)).toFloat()
                pts[3*i + 1] = y - (28 * sin(angle)).toFloat()
                pts[3*i + 2] = (.53 - .46 * cos(angle)).toFloat()
            }
            line(pts)
            for (i in 0..2) {
                val x = 550f + i * 50f
                val dx = (i - 1) * 22f
                line(floatArrayOf(x - dx, y + 26f, .94f, x + dx, y - 26f, .94f))
            }
        }
        fun renderPage(p: Page, export: Boolean) = Bitmap.createBitmap(1440, 636, Bitmap.Config.ARGB_8888).also {
            PageRenderer.drawPage(Canvas(it).apply { scale(2f, 2f) }, p, null, null, forExport = export)
        }
        val bytes = NotebookSerializer.write(Notebook("ink", "试写", arrayListOf(page)))
        val saved = NotebookSerializer.read("ink", bytes.inputStream()).pages.single()
        val original = renderPage(page, false)
        val export = renderPage(saved, true)
        try {
            assertTrue(original.sameAs(export))
            System.getenv("INKNOTE_PREVIEW_DIR")?.let { dir ->
                File(dir, "pen-sampler.png").outputStream().use { export.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        } finally {
            original.recycle()
            export.recycle()
        }
    }

    @Test fun predictedTipCachedStrokeAndExportAgreeAfterZoomChanges() {
        val points = FloatArray(210 * 3) { i ->
            when (i % 3) { 0 -> 15f + i / 3; 1 -> 90f; else -> .75f }
        }
        for (kind in listOf(StrokeKind.BRUSH, StrokeKind.CHISEL, StrokeKind.DASHED)) {
            val s = Stroke(kind, Color.BLACK, 10f, points)
            if (kind == StrokeKind.BRUSH) s.meta = StrokeTip(50, 95).metadata
            val expected = render(s)
            val live = StrokeBuilder.LivePath()
            val path = Path()
            for (minimum in listOf(0f, 4f, 14f)) {
                live.reset()
                for (n in listOf(74, 138, s.count)) {
                    live.update(kind, points, n, minOf(n + 3, s.count), s.width, s.constantWidth,
                        path, minimum, s.tip)
                }
                val preview = image {
                    PageRenderer.drawStrokePath(it, path, kind, s.color, s.width, points[2],
                        StrokeBuilder.useCenterline(s.constantWidth, s.width, minimum), false,
                        minInkWidth = minimum)
                }
                val saved = render(s, minimum)
                var seams = 0
                for (x in 0 until saved.width) for (y in 0 until saved.height) {
                    val a = Color.alpha(saved.getPixel(x, y))
                    val b = Color.alpha(preview.getPixel(x, y))
                    if (a != b) {
                        assertEquals("$kind at $minimum ($x,$y)", a.toDouble(), b.toDouble(), 1.0)
                        seams++
                    }
                }
                assertTrue("$kind at $minimum: $seams seam pixels", seams <= 4)
                assertTrue("$kind export at $minimum", expected.sameAs(render(s, minimum, export = true)))
            }
        }
    }
}
