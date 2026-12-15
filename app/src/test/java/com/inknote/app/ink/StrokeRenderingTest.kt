package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import com.inknote.app.App
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StrokeRenderingTest {
    @Test fun incrementalPreviewMatchesFinalInkAcrossChunkBoundaries() {
        val live = StrokeBuilder.LivePath()
        val path = Path()
        val size = 384
        val preview = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val saved = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val a = IntArray(size * size)
        val b = IntArray(a.size)
        for (kind in StrokeKind.entries) for (variable in listOf(false, true)) {
            live.reset()
            val pts = FloatArray(310 * 3)
            for (i in 0 until 310) {
                pts[i * 3] = 32f + i
                pts[i * 3 + 1] = 180f + 50f * sin(i / 12f)
                pts[i * 3 + 2] = if (variable) 0.5f + 0.4f * sin(i / 6f) else 0.55f
            }
            for (n in listOf(1, 2, 65, 66, 70, 71, 134, 200, 300)) {
                val stroke = Stroke(kind, 0x82224381.toInt(), 10f, pts.copyOf(n * 3))
                // A predicted tip is transient, even when the prefix is sealed on this frame.
                if (n > 2) live.update(kind, pts, n, n + 3, stroke.width, stroke.constantWidth, path)
                live.update(kind, pts, n, n, stroke.width, stroke.constantWidth, path)
                preview.eraseColor(Color.WHITE)
                saved.eraseColor(Color.WHITE)
                PageRenderer.drawStrokePath(Canvas(preview), path, kind, stroke.color, stroke.width, pts[2],
                    stroke.constantWidth && n > 1, darkPaper = false)
                PageRenderer.drawStroke(Canvas(saved), stroke)
                preview.getPixels(a, 0, size, 0, 0, size, size)
                saved.getPixels(b, 0, size, 0, 0, size, size)
                assertTrue(a.any { it != Color.WHITE })
                val diff = a.indices.count { abs(Color.red(a[it]) - Color.red(b[it])) > 2 }
                assertTrue("$kind variable=$variable count=$n differs at $diff pixels", diff <= 4)
            }
        }
    }
}
