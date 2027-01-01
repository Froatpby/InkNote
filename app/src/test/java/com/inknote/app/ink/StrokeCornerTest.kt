package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import com.inknote.app.App
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.StrokeTip
import java.io.File
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StrokeCornerTest {
    private val hook = floatArrayOf(
        24f, 24f, .65f, 96f, 24f, .86f, 96f, 108f, .97f, 65f, 83f, .4f)
    private val retrace = floatArrayOf(
        18f, 104f, .55f, 84f, 22f, .8f, 18f, 104f, .65f, 122f, 104f, .88f)
    private val shortReturn = floatArrayOf(
        28f, 18f, .4f, 106f, 72f, .91f, 101f, 70f, .83f, 44f, 112f, .62f)
    private fun stroke(kind: StrokeKind, points: FloatArray, width: Float = 8f) =
        Stroke(kind, Color.BLACK, width, points).apply {
            if (kind == StrokeKind.BRUSH) meta = StrokeTip(58, 95).metadata
        }
    private fun bitmap() = Bitmap.createBitmap(148, 144, Bitmap.Config.ARGB_8888)
    private fun coverage(image: Bitmap, x: Int, y: Int) =
        (x-1..x).maxOf { u -> (y-1..y).maxOf { v -> Color.alpha(image.getPixel(u,v)) } }

    @Test fun allSolidPensReachTheActualCornerAndTheHook() {
        for (kind in StrokeKind.entries.filterNot { it == StrokeKind.DASHED }) {
            for (points in listOf(hook, retrace, shortReturn)) {
                val bmp = bitmap()
                PageRenderer.drawStroke(Canvas(bmp), stroke(kind, points))
                for (i in 1..2) {
                    val x = points[i*3].toInt()
                    val y = points[i*3+1].toInt()
                    assertTrue("$kind missed ($x,$y)", coverage(bmp, x, y) > 90)
                }
                bmp.recycle()
            }
        }
    }

    @Test fun pathForDashesReachesBendsWithoutResettingTheDashPattern() {
        val s = stroke(StrokeKind.DASHED, hook, 3f)
        val measure = android.graphics.PathMeasure(StrokeBuilder.pathFor(s), false)
        assertEquals(72f + 84f + kotlin.math.hypot(31f, 25f), measure.length, .05f)
        assertFalse(measure.nextContour())
        val b = bitmap()
        PageRenderer.drawStroke(Canvas(b), s)
        val visible = (28..92).count { coverage(b, it, 24) > 96 }
        assertTrue(visible in 15..60)
        b.recycle()
    }

    @Test fun pressureDoesNotPinchOrDropOutWhenReversingIntoAShortHook() {
        for (kind in StrokeKind.entries.filter { it.pressureSensitive }) {
            for (delta in listOf(-1f, 0f, 1f, 3f)) {
                val pts = floatArrayOf(64f, 10f, .35f, 64f, 94f, .63f, 64f, 122f, .96f,
                    64f + delta, 95f, .71f, 54f, 85f, .42f)
                val image = bitmap()
                PageRenderer.drawStroke(Canvas(image), stroke(kind, pts, 9f))
                for (y in 20..122) {
                    assertTrue("$kind gap at $y near reversal $delta", coverage(image, 64, y) >= 120)
                }
                image.recycle()
            }
        }
    }

    @Test fun liveCacheSeamsOnEitherSideOfATurnMatchSavedInkAtDifferentZooms() {
        for (kind in StrokeKind.entries) for (pivot in 63..65) for (minimum in listOf(0f, 5f, 12f)) {
            val pts = FloatArray(132 * 3)
            for (i in 0..131) {
                pts[3*i] = 17f + minOf(i, pivot)
                pts[3*i+1] = 26f + maxOf(0, i - pivot)
                pts[3*i+2] = .45f + .004f*i
            }
            val s = Stroke(kind, 0x80000000.toInt(), 8f, pts)
            val line = StrokeBuilder.useCenterline(s.constantWidth, s.width, minimum)
            val n = if (line) 66 else if (kind == StrokeKind.BRUSH) 74 else 70
            val live = StrokeBuilder.LivePath()
            val path = Path()
            live.update(kind, pts, n, n + 2, s.width, s.constantWidth, path, minimum)
            live.update(kind, pts, s.count, s.count, s.width, s.constantWidth, path, minimum)
            val preview = bitmap()
            PageRenderer.drawStrokePath(Canvas(preview), path, kind, s.color, s.width,
                pts[2], line, false, minInkWidth = minimum)
            val saved = bitmap()
            PageRenderer.drawStroke(Canvas(saved), s, minInkWidth = minimum)
            val description = "$kind turn=$pivot min=$minimum"
            if (kind != StrokeKind.DASHED) {
                assertTrue(description, coverage(saved, 17 + pivot, 26) > 70)
            }
            for (x in 61..98) for (y in 15..51) {
                val a = Color.alpha(saved.getPixel(x, y))
                val b = Color.alpha(preview.getPixel(x, y))
                assertTrue(description, a <= 129 && b <= 129)
                if (abs(a-b) > 2) fail("$description at ($x,$y): $a vs $b")
            }
            preview.recycle()
            saved.recycle()
        }
    }

    @Test fun exportedTurnsReachTheSameSamplesAsTheCachedPage() {
        val image = Bitmap.createBitmap(1120, 344, Bitmap.Config.ARGB_8888)
        val c = Canvas(image)
        c.drawColor(Color.WHITE)
        val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xffd86649.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.4f
        }
        for ((i, samples) in listOf(hook, retrace, shortReturn, floatArrayOf(
            30f, 22f, .4f, 38f, 36f, .7f, 48f, 73f, .65f, 57f, 112f, 1f, 72f, 66f, .75f,
            82f, 37f, .8f, 90f, 73f, .82f, 101f, 104f, 1f, 117f, 62f, .35f)).withIndex()) {
            c.save()
            c.translate(22f + i * 275f, 33f)
            c.scale(2.05f, 2.05f)
            for (j in 0 until samples.size / 3) {
                c.drawCircle(samples[3*j], samples[3*j+1], 6.5f, guide)
            }
            val pen = stroke(StrokeKind.PEN, samples, 7f)
            PageRenderer.drawStroke(c, pen)
            c.restore()
            val out = bitmap()
            val cached = bitmap()
            PageRenderer.drawStroke(Canvas(out), pen, forExport = true)
            PageRenderer.drawStroke(Canvas(cached), pen)
            assertTrue(cached.sameAs(out))
            assertTrue(coverage(out, samples[3].toInt(), samples[4].toInt()) > 90)
            out.recycle()
            cached.recycle()
        }
        System.getenv("INKNOTE_PREVIEW_DIR")?.let { dir ->
            File(dir, "turn-sample.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        image.recycle()
    }
}
