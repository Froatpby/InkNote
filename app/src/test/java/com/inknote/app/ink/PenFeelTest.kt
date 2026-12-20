package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Path
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.data.NotebookSerializer
import com.inknote.app.model.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PenFeelTest {
    @Test fun defaultsPreservePressureAndAdjustedRangeIsMonotone() {
        for (kind in StrokeKind.entries) {
            val p = PenFeel.load(kind)
            for (i in 5..100) assertEquals(i * .01f, p.penForce(i * .01f), 0f)
            if (!kind.pressureSensitive) continue
            val light = p.copy(sensitivity = 100)
            val firm = p.copy(sensitivity = 0)
            assertTrue(light.penForce(.4f) > p.penForce(.4f))
            assertTrue(firm.penForce(.4f) < p.penForce(.4f))
            for (s in listOf(0, 50, 100)) {
                val q = p.copy(sensitivity = s, light = 48, heavy = 86)
                fun width(v: Float) = StrokeBuilder.radius(kind, 2f, q.penForce(v))
                assertEquals(.48f, width(.05f), .001f)
                assertEquals(.86f, width(1f), .001f)
                for (i in 6..100) assertTrue(width((i-1)*.01f) <= width(i*.01f))
            }
        }
    }

    @Test fun damagedSettingsAreBoundedAndFixedPensStayFixed() {
        Prefs.putString("penFeel.PEN", "bad data")
        assertEquals(PenFeel(StrokeKind.PEN), PenFeel.load(StrokeKind.PEN))
        val bad = JSONObject().put("sensitivity", -6).put("heavy", 12).put("light", 300)
            .put("start", 500).put("speed", 900).toString()
        for (kind in StrokeKind.entries) {
            Prefs.putString("penFeel.${kind.name}", bad)
            val p = PenFeel.load(kind)
            if (kind.pressureSensitive) {
                assertEquals(99, p.light)
                assertEquals(100, p.heavy)
                assertEquals(100, p.tip.start)
                assertEquals(0, p.sensitivity)
                assertEquals(100, p.speed)
            } else assertEquals(PenFeel(kind), p)
        }
    }

    private fun sample(tip: StrokeTip) = Stroke(StrokeKind.PEN, Color.BLACK, 16f,
        FloatArray(180 * 3) { i ->
            when (i % 3) { 0 -> 18f + (i / 3) * 2f; 1 -> 32f; else -> .7f }
        }).also { it.meta = tip.metadata }

    private fun image(draw: (Canvas) -> Unit) = Bitmap.createBitmap(410, 64, Bitmap.Config.ARGB_8888)
        .also { draw(Canvas(it)) }

    @Test fun tipsSurviveStudyMetadataCopySavingAndExportWithoutAffectingOldInk() {
        val tip = StrokeTip(0, 95)
        val normal = sample(StrokeTip.AUTO)
        val original = sample(tip)
        assertTrue(normal.constantWidth)
        assertFalse(original.constantWidth)
        val copy = original.withColor(Color.BLACK).transformed(Matrix())
        copy.meta = JSONObject(copy.meta).put("question", "练习").toString()
        val page = Page().apply { items.addAll(listOf(normal, original, copy)) }
        val data = NotebookSerializer.write(Notebook("test", "test", arrayListOf(page)))
        val index = NotebookSerializer.readIndex("test", data.inputStream())
        assertEquals(copy.uid, index.pages.single().items.single().uid)
        PenFeel.save(listOf(PenFeel(StrokeKind.PEN, tip = StrokeTip(100, 0))))
        val strokes = NotebookSerializer.read("test", data.inputStream()).pages.single().items.filterIsInstance<Stroke>()
        assertTrue(strokes.first().constantWidth)
        val expected = image { PageRenderer.drawStroke(it, original) }
        assertFalse(expected.sameAs(image { PageRenderer.drawStroke(it, normal) }))
        for (saved in strokes.drop(1)) {
            assertEquals(tip, saved.tip)
            assertTrue(expected.sameAs(image { PageRenderer.drawStroke(it, saved, forExport = true) }))
        }
    }

    @Test fun longLiveOutlineMatchesCommittedCustomTipAtDifferentDisplayMinimums() {
        val s = sample(StrokeTip(80, 12))
        val live = StrokeBuilder.LivePath()
        val path = Path()
        for (minimum in listOf(0f, 4f, 18f)) {
            for (i in 1..s.count) live.update(s.kind, s.points, i, i, s.width, s.constantWidth, path, minimum, s.tip)
            val preview = image { PageRenderer.drawStrokePath(it, path, s.kind, s.color, s.width, s.points[2],
                StrokeBuilder.useCenterline(s.constantWidth, s.width, minimum), false, minInkWidth = minimum) }
            assertTrue(preview.sameAs(image { PageRenderer.drawStroke(it, s, minInkWidth = minimum) }))
        }
    }
}
