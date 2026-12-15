package com.inknote.app.ink

import android.graphics.RenderNode
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.RadioButton
import android.widget.RadioGroup
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import com.inknote.app.model.PageItem
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.TextItem
import com.inknote.app.ui.UiKit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "mdpi")
class CanvasFollowTest {
    private var time = 2000L
    private var down = 0L

    private fun InkCanvasView.input(action: Int, vararg xs: Float, pen: Boolean = true, row: Float = 500f, force: Float = 0.55f) {
        time += 16
        if (action == MotionEvent.ACTION_DOWN) down = time
        val pointers = Array(xs.size) { i -> MotionEvent.PointerProperties().apply {
            id = i
            toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
        } }
        val coords = Array(xs.size) { i -> MotionEvent.PointerCoords().apply {
            x = xs[i]; y = row; pressure = force
        } }
        val source = if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(down, time, action, xs.size, pointers, coords,
            0, 0, 1f, 1f, 0, 0, source, 0)
        try { assertTrue(onTouchEvent(event)) } finally { event.recycle() }
    }

    private fun canvas(infinite: Boolean = false) = InkCanvasView(App.instance).apply {
        layout(0, 0, 1000, 1000)
        val page = Page(width = 1000f, height = 1000f, isInfinite = infinite)
        setDocument(Notebook("follow", "笔记", arrayListOf(page)), context.cacheDir, null)
    }

    private fun InkCanvasView.pinchZoom(ratio: Float = 2f) {
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        val span = if (ratio > 4f) 35f else 100f
        val target = span * ratio
        input(MotionEvent.ACTION_DOWN, 500f - span, pen = false)
        input(MotionEvent.ACTION_POINTER_DOWN or second, 500f - span, 500f + span, pen = false)
        input(MotionEvent.ACTION_MOVE, 500f - target, 500f + target, pen = false)
        input(MotionEvent.ACTION_POINTER_UP or second, 500f - target, 500f + target, pen = false)
        input(MotionEvent.ACTION_UP, 500f - target, pen = false)
        assertEquals(ratio, zoomRatio(), 0.001f)
    }

    @Test fun fingerStabilizationAndSubpixelLiftAreIndependentOfZoomAndWidth() {
        Prefs.stylusOnly = false
        for (infinite in listOf(false, true)) {
            for (zoom in listOf(if (infinite) 0.16f else 0.35f, 1f, 2f, 6f, 12f)) {
                val view = canvas(infinite)
                if (zoom != 1f) view.pinchZoom(zoom)
                val page = view.notebook!!.pages.single()
                assertTrue(page.items.isEmpty())
                for (kind in StrokeKind.entries) {
                    view.tool = Tool.valueOf(kind.name)
                    val widths = if (kind == StrokeKind.HIGHLIGHTER) listOf(6f, 14f, 38f) else listOf(0.5f, 2f, 10f)
                    for (width in widths) {
                        view.strokeWidth[kind.ordinal] = width
                        view.input(MotionEvent.ACTION_DOWN, 450f, pen = false, row = 250f)
                        view.input(MotionEvent.ACTION_MOVE, 460f, pen = false, row = 251f)
                        view.input(MotionEvent.ACTION_MOVE, 470f, pen = false, row = 250f)
                        view.input(MotionEvent.ACTION_UP, 470.125f, pen = false, row = 250f)
                        val stroke = page.items.last() as Stroke
                        assertEquals(kind, stroke.kind)
                        assertEquals(width, stroke.width, 0f)
                        assertTrue(stroke.constantWidth)
                        assertEquals(4, stroke.count)
                        val pts = stroke.points
                        assertEquals(20.125f, (pts[9] - pts[0]) * view.scale, 0.003f)
                        assertEquals(0f, (pts[10] - pts[1]) * view.scale, 0.003f)
                        assertEquals(0.625f, (pts[4] - pts[1]) * view.scale, 0.003f)
                    }
                }
            }
        }
    }

    @Test fun pressureAndHistorySurviveBatchedInputAndLift() {
        val view = canvas()
        view.input(MotionEvent.ACTION_DOWN, 300f, force = 0.15f)
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val pt = MotionEvent.PointerCoords().apply { x = 320f; y = 500f; pressure = 0.4f }
        val event = MotionEvent.obtain(down, time + 4, MotionEvent.ACTION_MOVE, 1, arrayOf(props), arrayOf(pt),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
        pt.x = 340f; pt.pressure = 0.8f
        event.addBatch(time + 8, arrayOf(pt), 0)
        try { view.onTouchEvent(event) } finally { event.recycle() }
        view.input(MotionEvent.ACTION_UP, 360f, force = 0f)
        val stroke = view.notebook!!.pages.single().items.single() as Stroke
        assertFalse(stroke.constantWidth)
        assertEquals(4, stroke.count)
        assertArrayEquals(floatArrayOf(0.15f, 0.4f, 0.8f, 0.8f), FloatArray(4) { stroke.points[it * 3 + 2] }, 0.001f)
    }

    @Test fun longStrokeAndMixedUndoPreserveLayerAndIdentity() {
        val view = canvas()
        Prefs.stylusOnly = false
        Prefs.scribbleErase = false
        val page = view.notebook!!.pages.single()
        page.layerState = """{"current":"notes","layers":{"notes":{}}}"""
        view.input(MotionEvent.ACTION_DOWN, 200f, pen = false)
        for (i in 1..2048) view.input(MotionEvent.ACTION_MOVE, 200f + i * 0.28f, pen = false)
        view.input(MotionEvent.ACTION_UP, 800f, pen = false)
        val stroke = page.items.single() as Stroke
        assertEquals(2050, stroke.count)
        assertEquals("notes", stroke.layer)
        view.putText(0, null, TextItem("abc", 10f, 15f, 100f, 16f, -1))
        view.input(MotionEvent.ACTION_DOWN, 300f, pen = false)
        view.input(MotionEvent.ACTION_UP, 300f, pen = false)
        val original = page.items.toList()
        assertEquals(1, (original.last() as Stroke).count)
        repeat(3) { view.undoAction() }
        assertTrue(page.items.isEmpty())
        repeat(3) { view.redoAction() }
        assertEquals(original, page.items)
        view.undoAction()
        view.input(MotionEvent.ACTION_DOWN, 600f, pen = false)
        view.input(MotionEvent.ACTION_CANCEL, 610f, pen = false)
        assertEquals(2, page.items.size)
        assertTrue(view.undo.canRedo)
        view.input(MotionEvent.ACTION_DOWN, 620f, pen = false)
        view.input(MotionEvent.ACTION_UP, 630f, pen = false)
        assertFalse(view.undo.canRedo)
    }

    // A tap at the previous tip should land on the same document point after panning.
    private fun InkCanvasView.write(left: Boolean = false): Float {
        fun at(x: Float) = if (left) 1000f - x else x
        input(MotionEvent.ACTION_DOWN, at(900f))
        input(MotionEvent.ACTION_MOVE, at(940f))
        input(MotionEvent.ACTION_MOVE, at(980f))
        input(MotionEvent.ACTION_MOVE, at(980f))
        input(MotionEvent.ACTION_UP, at(980f))
        val items = notebook!!.pages.single().items
        val points = (items.last() as Stroke).points
        input(MotionEvent.ACTION_DOWN, at(980f))
        input(MotionEvent.ACTION_UP, at(980f))
        val tap = (items.last() as Stroke).points
        assertEquals(points[points.size - 3], tap[0], 0.001f)
        assertEquals(points[1], tap[1], 0.001f)
        return (tap[0] - points[0]) * scale
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun recordedPagesSurviveAppendUndoAndPan() {
        Prefs.stylusOnly = false
        val target = RenderNode("test")
        target.setPosition(0, 0, 1000, 1000)
        for (infinite in listOf(false, true)) {
            val view = canvas(infinite)
            fun draw() {
                val c = target.beginRecording()
                try {
                    assertTrue(c.isHardwareAccelerated)
                    view.draw(c)
                } finally {
                    target.endRecording()
                }
            }
            draw()
            repeat(70) { i ->
                view.input(MotionEvent.ACTION_DOWN, 200f + i, pen = false)
                view.input(MotionEvent.ACTION_UP, 210f + i, pen = false)
                draw()
            }
            repeat(10) { view.undoAction() }
            draw()
            repeat(10) { view.redoAction() }
            view.tool = Tool.HAND
            view.input(MotionEvent.ACTION_DOWN, 10f, pen = false)
            view.input(MotionEvent.ACTION_MOVE, 900f, pen = false)
            draw()
            view.input(MotionEvent.ACTION_UP, 900f, pen = false)
            assertEquals(70, view.notebook!!.pages.single().items.size)
        }
        target.discardDisplayList()
    }

    @Test fun latePagesKeepSmallMovementsAtHighZoom() {
        val view = canvas()
        val book = view.notebook!!
        repeat(2047) { book.pages.add(Page(width = 1000f, height = 1000f)) }
        view.relayout()
        view.scrollToPage(book.pages.lastIndex)
        view.pinchZoom(12f)
        Prefs.stylusOnly = false
        view.input(MotionEvent.ACTION_DOWN, 450f, pen = false, row = 500f)
        view.input(MotionEvent.ACTION_UP, 450f, pen = false, row = 500.5f)
        val pts = (book.pages.last().items.single() as Stroke).points
        assertEquals(0.5f, (pts[4] - pts[1]) * view.scale, 0.002f)
    }

    @Test fun autoReturnToPenDoesNotRollBackCommittedErasure() {
        val view = canvas()
        view.input(MotionEvent.ACTION_DOWN, 400f)
        view.input(MotionEvent.ACTION_UP, 400f)
        val items = view.notebook!!.pages.single().items
        val original = items.single()
        view.tool = Tool.ERASER
        view.listener = object : InkCanvasView.Listener {
            override fun onErased() { view.tool = Tool.PEN }
        }
        view.input(MotionEvent.ACTION_DOWN, 400f)
        view.input(MotionEvent.ACTION_UP, 400f)
        assertTrue(view.notebook!!.pages.single().items.isEmpty())
        assertEquals(Tool.PEN, view.tool)
        view.undoAction()
        assertSame(original, view.notebook!!.pages.single().items.single())
        view.undoAction()
        assertTrue(view.notebook!!.pages.single().items.isEmpty())
    }

    @Test fun smallEraserCanCutBetweenSparseSamplesWithoutLosingEnds() {
        val view = canvas()
        val page = view.notebook!!.pages.single()
        val stroke = Stroke(StrokeKind.PEN, -1, 0.5f, floatArrayOf(0f, 100f, 0.2f, 960f, 100f, 0.8f))
        page.items.add(stroke)
        val before = linkedMapOf<Page, List<PageItem>>()
        assertTrue(view.erasePageSegment(0, 494f, 80f, 494f, 120f, 0.3f, before))
        view.commitExternalErase(before)
        val pieces = page.items.filterIsInstance<Stroke>()
        assertEquals(2, pieces.size)
        assertEquals(0f, pieces.first().points[0], 0f)
        assertEquals(960f, pieces.last().points[pieces.last().points.size - 3], 0f)
        assertTrue(pieces.first().bounds.right < 495f)
        assertTrue(pieces.last().bounds.left > 493f)
        assertNotEquals(pieces.first().uid, pieces.last().uid)
        assertEquals(0.51f, pieces.last().points[2], 0.01f)
        view.undoAction()
        assertSame(stroke, page.items.single())
    }

    @Test fun followsStylusOnZoomedPageInBothDirections() {
        val view = canvas()
        assertEquals(80f, view.write(), 0.001f)
        time += 600 // Wait past the 550 ms palm rejection interval after pen-up.
        view.pinchZoom()
        val right = view.write()
        assertTrue(right > 80f && right <= 81.29f)
        assertEquals(-right, view.write(left = true), 0.001f)
        assertEquals(2f, view.zoomRatio(), 0.001f)
    }

    @Test fun respectsToolAndSettingOnInfiniteCanvas() {
        val view = canvas(infinite = true)
        for (tool in listOf(Tool.PEN, Tool.PENCIL, Tool.BALLPOINT)) {
            view.tool = tool
            assertTrue(view.write() > 80.1f)
        }
        view.tool = Tool.HIGHLIGHTER
        assertEquals(80f, view.write(), 0.001f)
        view.tool = Tool.PEN
        Prefs.writingFollow = WritingFollow.OFF
        assertEquals(80f, view.write(), 0.001f)
    }

    @Test fun penWobblePreservesInkWithoutScrolling() {
        val view = canvas(infinite = true)
        view.input(MotionEvent.ACTION_DOWN, 980f)
        for (i in 1..30) {
            val x = if (i % 2 == 0) 979f else 981f
            view.input(MotionEvent.ACTION_MOVE, x, row = 500f + 3f * i)
        }
        view.input(MotionEvent.ACTION_UP, 980f, row = 590f)
        val pts = (view.notebook!!.pages.single().items.single() as Stroke).points
        assertEquals(1f, (pts[3] - pts[0]) * view.scale, 0.001f)
        assertEquals(pts[0], pts[pts.size - 3], 0.001f)
        assertEquals(90f, (pts[pts.size - 2] - pts[1]) * view.scale, 0.001f)
    }

    @Test fun speedControlRemembersSelection() {
        fun buttons(): RadioGroup = UiKit.writingFollowControl(App.instance).run {
            getChildAt(childCount - 1) as RadioGroup
        }
        assertEquals(WritingFollow.GENTLE, Prefs.writingFollow)
        val group = buttons()
        for (mode in WritingFollow.entries) {
            group.getChildAt(mode.ordinal).performClick()
            assertEquals(mode, Prefs.writingFollow)
            val restored = buttons()
            val button = restored.getChildAt(mode.ordinal) as RadioButton
            assertTrue(button.isChecked)
            assertEquals(mode.label, button.text.toString())
        }
    }
}
