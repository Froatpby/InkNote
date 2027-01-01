package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.view.InputDevice
import android.view.MotionEvent
import android.widget.RadioButton
import android.widget.RadioGroup
import com.inknote.app.App
import com.inknote.app.Prefs
import com.inknote.app.model.Notebook
import com.inknote.app.model.ImageItem
import com.inknote.app.model.Page
import com.inknote.app.model.PageItem
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.TapeItem
import com.inknote.app.model.Template
import com.inknote.app.model.TextItem
import com.inknote.app.ui.UiKit
import java.io.File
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

    private fun InkCanvasView.input(action: Int, vararg xs: Float, pen: Boolean = true, row: Float = 500f,
                                    force: Float = 0.55f, major: Float = 0f, flags: Int = 0, device: Int = 0) {
        time += 16
        if (action == MotionEvent.ACTION_DOWN) down = time
        val pointers = Array(xs.size) { i -> MotionEvent.PointerProperties().apply {
            id = i
            toolType = if (pen) MotionEvent.TOOL_TYPE_STYLUS else MotionEvent.TOOL_TYPE_FINGER
        } }
        val coords = Array(xs.size) { i -> MotionEvent.PointerCoords().apply {
            x = xs[i]; y = row; pressure = force; touchMajor = if (i == xs.lastIndex) major else 0f
        } }
        val source = if (pen) InputDevice.SOURCE_STYLUS else InputDevice.SOURCE_TOUCHSCREEN
        val event = MotionEvent.obtain(down, time, action, xs.size, pointers, coords,
            0, 0, 1f, 1f, device, 0, source, flags)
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

    @Test fun fastBoardPanAndPinchIncludeCoordinatesOnlyDeliveredAtLift() {
        val view = canvas(true)
        view.stylusOnlyOverride = true
        val anchor = InkCanvasView.Selection(0,listOf(TextItem("a",10f,10f,80f,24f,Color.BLACK)))
        val before = view.selectionScreenRect(anchor)
        view.input(MotionEvent.ACTION_DOWN, 160f, pen = false)
        view.input(MotionEvent.ACTION_UP, 320f, pen = false)
        assertEquals(before.left + 160,view.selectionScreenRect(anchor).left,.001f)
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        view.input(MotionEvent.ACTION_DOWN,400f,pen=false)
        view.input(MotionEvent.ACTION_POINTER_DOWN or second,400f,600f,pen=false)
        view.input(MotionEvent.ACTION_POINTER_UP or second,450f,550f,pen=false)
        view.input(MotionEvent.ACTION_UP,450f,pen=false)
        assertEquals(.5f,view.zoomRatio(),.001f)
    }

    @Test fun pinchStartingOutsideCropKeepsTheOriginalSourceRegion() {
        for (board in listOf(false,true)) {
            val view = canvas(board)
            val captures = mutableListOf<RectF>()
            view.cropCaptureMode = true
            view.listener = object : InkCanvasView.Listener {
                override fun onCropCaptured(pageIndex: Int, pageRect: RectF) { captures.add(pageRect) }
            }
            repeat(2) {
                view.input(MotionEvent.ACTION_DOWN,510f,pen=false,row=390f)
                view.input(MotionEvent.ACTION_UP,660f,pen=false,row=590f)
                if (it == 1) view.pinchZoom(2f)
                assertTrue(view.confirmCropCapture())
            }
            val a = captures.first()
            val b = captures.last()
            assertEquals(a.left,b.left,.01f)
            assertEquals(a.top,b.top,.01f)
            assertEquals(a.right,b.right,.01f)
            assertEquals(a.bottom,b.bottom,.01f)
        }
    }

    @Test fun flingingOnDistantPartOfBoardDoesNotReturnToOrigin() {
        val view = canvas(true)
        view.stylusOnlyOverride = true
        val page = view.notebook!!.pages.single()
        val note = TextItem("test",900000f,-900000f,120f,20f,Color.BLACK)
        val anchor = InkCanvasView.Selection(0,listOf(note))
        view.focusPage(page.id,note.bounds)
        view.input(MotionEvent.ACTION_DOWN,350f,pen=false)
        view.input(MotionEvent.ACTION_MOVE,385f,pen=false)
        view.input(MotionEvent.ACTION_MOVE,420f,pen=false)
        view.input(MotionEvent.ACTION_UP,455f,pen=false)
        val before = view.selectionScreenRect(anchor)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(5))
        view.computeScroll()
        val after = view.selectionScreenRect(anchor)
        assertTrue("fling should move a short way: $before to $after",after.left - before.left in 1f..3000f)
        assertEquals(before.top,after.top,.25f)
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
                        assertEquals(kind != StrokeKind.BRUSH, stroke.constantWidth)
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

    private fun InkCanvasView.touchLine(x1: Float, x2: Float, y: Float = 500f) {
        input(MotionEvent.ACTION_DOWN, x1, pen = false, row = y)
        input(MotionEvent.ACTION_MOVE, (x1 + x2) / 2f, pen = false, row = y)
        input(MotionEvent.ACTION_UP, x2, pen = false, row = y)
    }

    @Test fun pinchImmediatelyAfterPenLiftWorksWithoutAccidentalUndo() {
        Prefs.stylusOnly = true
        val v = canvas()
        v.touchLineWithPen(200f, 300f)
        v.pinchZoom()
        assertEquals(1, v.notebook!!.pages.single().items.size)
    }

    @Test fun eraseIndexPreservesDistantStrokesAndLockedLayers() {
        val v = canvas()
        val page = v.notebook!!.pages.single()
        page.layerState = """{"layers":{"lock":{"locked":true}}}"""
        val original = List(512) { i ->
            val x = if (i < 128) 100f else if (i < 384) 500f else 900f
            Stroke(StrokeKind.PEN, -1, 1f, floatArrayOf(x, 500f, 0.6f)).apply {
                if (i % 10 == 0) layer = "lock"
            }
        }
        page.items.addAll(original)
        v.eraserPartial = false
        v.tool = Tool.ERASER
        v.input(MotionEvent.ACTION_DOWN, 111f)
        v.input(MotionEvent.ACTION_MOVE, 300f)
        v.input(MotionEvent.ACTION_UP, 500f)
        assertEquals(original.filter { it.layer == "lock" || it.points[0] == 900f }, page.items)
        v.undoAction()
        assertEquals(original, page.items)
    }

    @Test fun pinchAtLimitCannotTriggerTapUndo() {
        Prefs.stylusOnly = false
        Prefs.fingerTapUndo = true
        val v = canvas()
        v.pinchZoom(12f)
        v.touchLine(445f, 555f)
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        fun twoFingers(spread: Boolean) {
            v.input(MotionEvent.ACTION_DOWN, 400f, pen = false)
            v.input(MotionEvent.ACTION_POINTER_DOWN or second, 400f, 600f, pen = false)
            if (spread) v.input(MotionEvent.ACTION_MOVE, 300f, 700f, pen = false)
            v.input(MotionEvent.ACTION_POINTER_UP or second, 400f, 600f, pen = false)
            v.input(MotionEvent.ACTION_UP, 400f, pen = false)
        }
        twoFingers(true)
        assertEquals(1, v.notebook!!.pages.single().items.size)
        twoFingers(false)
        assertTrue(v.notebook!!.pages.single().items.isEmpty())
    }

    @Test fun slowPinchAndSingleStepPinchUseTheSameAnchorAndScale() {
        val v = canvas()
        val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
        v.input(MotionEvent.ACTION_DOWN, 400f, pen = false)
        v.input(MotionEvent.ACTION_POINTER_DOWN or second, 400f, 600f, pen = false)
        for (i in 1..100) v.input(MotionEvent.ACTION_MOVE, 400f-i, 600f+i, pen = false)
        v.input(MotionEvent.ACTION_POINTER_UP or second, 300f, 700f, pen = false)
        v.input(MotionEvent.ACTION_UP, 300f, pen = false)
        assertEquals(2f, v.zoomRatio(), 0.001f)
    }

    @Test fun widthChangeKeepsTheWritingLocationOnPaperAndInfiniteCanvas() {
        for (infinite in listOf(false, true)) {
            val v = canvas(infinite)
            v.pinchZoom(3f)
            v.input(MotionEvent.ACTION_DOWN, 500f)
            v.input(MotionEvent.ACTION_UP, 500f)
            v.layout(0, 0, 720, 1000)
            v.input(MotionEvent.ACTION_DOWN, 360f)
            v.input(MotionEvent.ACTION_UP, 360f)
            val marks = v.notebook!!.pages.single().items.filterIsInstance<Stroke>()
            assertArrayEquals(marks.first().points, marks.last().points, 0.001f)
        }
    }

    @Test fun snapshotDuringEraserDragOnlyIncludesCommittedEdits() {
        val v = canvas()
        v.touchLineWithPen(300f, 500f)
        val ink = v.notebook!!.pages.single().items.single()
        v.tool = Tool.ERASER
        v.eraserPartial = false
        v.input(MotionEvent.ACTION_DOWN, 400f)
        assertTrue(v.notebook!!.pages.single().items.isEmpty())
        assertSame(ink, v.snapshotPages().single().items.single())
        assertSame(ink, v.snapshotPage(0)!!.items.single())
        v.input(MotionEvent.ACTION_CANCEL, 400f)
        assertSame(ink, v.notebook!!.pages.single().items.single())
    }

    private fun InkCanvasView.touchLineWithPen(from: Float, to: Float, y: Float = 500f) {
        input(MotionEvent.ACTION_DOWN, from, row = y)
        input(MotionEvent.ACTION_UP, to, row = y)
    }

    @Test fun fastCrossPageEraseIsOneUndoableGesture() {
        val v = canvas()
        val pages = arrayListOf(Page(width = 1000f, height = 400f), Page(width = 1000f, height = 400f))
        v.setDocument(Notebook("erase","test",pages), v.context.cacheDir, null)
        v.touchLineWithPen(400f, 600f, 360f)
        v.touchLineWithPen(400f, 600f, 455f)
        val original = pages.map { it.items.single() }
        v.tool = Tool.ERASER
        v.eraserPartial = false
        v.input(MotionEvent.ACTION_DOWN, 500f, row = 310f)
        v.input(MotionEvent.ACTION_UP, 500f, row = 510f)
        assertTrue(pages.all { it.items.isEmpty() })
        v.undoAction()
        assertEquals(original, pages.map { it.items.single() })
        v.redoAction()
        assertTrue(pages.all { it.items.isEmpty() })
    }

    @Test fun lockedAndHiddenLayersRejectInkImagesTextAndSelectionChanges() {
        for (flag in listOf("locked", "hidden", "readOnly")) {
            val view = canvas()
            val page = view.notebook!!.pages.first()
            view.pasteText("原文", 14f, Color.BLACK)
            val old = page.items.single() as TextItem
            view.copySelection()
            if (flag == "readOnly") view.readOnly = true
            else page.layerState = """{"current":"base","layers":{"base":{"$flag":true}}}"""
            view.recolorSelection(Color.BLUE)
            view.duplicateSelection()
            view.deleteSelection()
            view.tool = Tool.PEN
            view.touchLineWithPen(250f, 420f)
            view.putText(0, old, null)
            view.pasteText("粘贴", 14f, Color.RED)
            view.insertImage("test.png", 64, 48)
            assertFalse(view.paste(0, 80f, 80f))
            assertEquals(flag, listOf(old), page.items)
            assertEquals(Tool.PEN, view.tool)
            assertNull(view.selection)
        }
    }

    @Test fun editedTextSelectionTracksTheReplacementAndStaleEditsCannotResurrectIt() {
        val view = canvas()
        view.pasteText("原文", 14f, Color.BLACK)
        val page = view.notebook!!.pages.first()
        val old = page.items.single() as TextItem
        val update = TextItem("改后", 10f, 10f, 100f, 14f, Color.BLUE)
        view.putText(0, old, update)
        assertSame(update, view.selection!!.items.single())
        view.deleteSelection()
        view.putText(0, old, update)
        assertTrue(page.items.isEmpty())
    }

    @Test fun quickTapeDragUsesTheReleasePosition() {
        val v = canvas()
        v.tool = Tool.TAPE
        v.touchLineWithPen(250f, 450f)
        val tape = v.notebook!!.pages.single().items.single() as TapeItem
        assertEquals(200f, (tape.x2 - tape.x1) * v.scale, 0.001f)
    }

    @Test fun liftAlwaysSeparatesRapidAdjacentUnderlinesByDefault() {
        App.instance.getSharedPreferences("prefs", 0).edit().putBoolean("repairTouchGaps", true).apply()
        assertFalse(Prefs.joinSeparateTouches)
        Prefs.stylusOnly = false
        for (pdf in listOf(false, true)) for (zoom in listOf(0.35f, 1f, 2f)) {
            val view = canvas()
            val page = view.notebook!!.pages.single()
            if (pdf) page.pdfIndex = 0
            if (zoom != 1f) view.pinchZoom(zoom)
            for (width in listOf(0.5f, 8f)) {
                view.strokeWidth[0] = width
                view.touchLine(416f, 490f, 145f)
                val first = page.items.single()
                time -= 15
                view.touchLine(498f, 560f, 145f)
                assertEquals(2, page.items.size)
                view.undoAction()
                assertSame(first, page.items.single())
                view.undoAction()
                assertTrue(page.items.isEmpty())
            }
        }
    }

    @Test fun tinyStrokesAreNotMistakenForScribbleErasure() {
        Prefs.stylusOnly = false
        Prefs.scribbleErase = true
        for (span in listOf(8f, 48f)) {
            val view = canvas()
            view.pinchZoom(0.35f)
            view.touchLine(450f, 450f + span, 180f)
            view.input(MotionEvent.ACTION_DOWN, 450f, row = 180f, pen = false)
            repeat(21) { i ->
                view.input(MotionEvent.ACTION_MOVE, if (i % 2 == 0) 450f + span else 450f, row = 180f, pen = false)
            }
            view.input(MotionEvent.ACTION_UP, 450f + span, row = 180f, pen = false)
            assertEquals(if (span < 12) 2 else 0, view.notebook!!.pages.single().items.size)
        }
    }

    @Test fun compactHooksRetainSmallMovementsInBothThinAndThickInk() {
        Prefs.stylusOnly = false
        val view = canvas()
        view.pinchZoom(0.35f)
        for (width in listOf(0.5f, 8f)) {
            view.strokeWidth[0] = width
            view.input(MotionEvent.ACTION_DOWN, 430f, row = 160f, pen = false)
            view.input(MotionEvent.ACTION_MOVE, 430.15f, row = 160f, pen = false)
            view.input(MotionEvent.ACTION_MOVE, 430.15f, row = 160.15f, pen = false)
            view.input(MotionEvent.ACTION_UP, 430.15f, row = 162f, pen = false)
            val line = view.notebook!!.pages.single().items.last() as Stroke
            assertEquals(4, line.count)
            assertEquals(width, line.width, 0f)
        }
    }

    @Test fun restingPalmDuringAShortTouchStrokeDoesNotDiscardIt() {
        Prefs.stylusOnly = false
        val view = canvas()
        view.pinchZoom(0.35f)
        for (width in listOf(0.5f, 8f)) {
            view.strokeWidth[0] = width
            val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            view.input(MotionEvent.ACTION_DOWN, 450f, pen = false, row = 160f)
            view.input(MotionEvent.ACTION_MOVE, 456f, pen = false, row = 160f)
            view.input(MotionEvent.ACTION_POINTER_DOWN or second, 460f, 650f, pen = false, row = 160f, major = 50f)
            view.input(MotionEvent.ACTION_MOVE, 475f, 650f, pen = false, row = 160f, major = 50f)
            view.input(MotionEvent.ACTION_POINTER_UP or second, 490f, 650f, pen = false, row = 160f, major = 50f)
            view.input(MotionEvent.ACTION_UP, 498f, pen = false, row = 160f)
            val line = view.notebook!!.pages.single().items.single() as Stroke
            assertEquals(6, line.count)
            assertEquals(48f, (line.points[line.points.size - 3] - line.points[0]) * view.scale, 0.01f)
            assertEquals(0.35f, view.zoomRatio(), 0.001f)
            view.undoAction()
        }
    }

    @Test fun capacitivePenRejoinsOneHorizontalStrokeAtDifferentZooms() {
        Prefs.stylusOnly = false
        Prefs.joinSeparateTouches = true
        for (zoom in listOf(0.16f, 0.35f, 1f, 3f)) {
            val view = canvas(infinite = zoom < 0.35f)
            if (zoom != 1f) view.pinchZoom(zoom)
            val page = view.notebook!!.pages.single()
            page.layerState = """{"current":"notes","layers":{"notes":{}}}"""
            val y = if (zoom == 0.35f) 180f else 500f
            view.touchLine(450f, 480f, y)
            val original = page.items.single() as Stroke
            time += 24
            view.touchLine(495f, 516f, y + 0.6f)
            view.touchLine(524f, 546f, y + 0.3f)
            assertEquals("zoom=$zoom", 1, page.items.size)
            val line = page.items.single() as Stroke
            assertEquals(original.uid, line.uid)
            assertEquals("notes", line.layer)
            assertEquals(9, line.count)
            assertEquals(96f, (line.points[line.points.size - 3] - line.points[0]) * view.scale, 0.005f)
            view.undoAction()
            assertTrue(page.items.isEmpty())
            assertFalse(view.undo.canUndo)
            view.redoAction()
            assertSame(line, page.items.single())
        }
    }

    @Test @Config(qualifiers = "xhdpi")
    fun touchGapsUseScreenDensityAndPageIdentity() {
        Prefs.stylusOnly = false
        Prefs.joinSeparateTouches = true
        val view = canvas()
        val firstPage = view.notebook!!.pages.single()
        view.touchLine(401f, 449f)
        view.touchLine(479f, 524f)
        assertEquals(1, firstPage.items.size)
        view.touchLine(564f, 610f)
        assertEquals(2, firstPage.items.size)
        val other = Page(width = 1000f, height = 1000f)
        view.setDocument(Notebook("second", "另一本", arrayListOf(other)), view.context.cacheDir, null)
        view.touchLine(620f, 650f)
        assertEquals(3, (other.items.single() as Stroke).count)
        assertEquals(2, firstPage.items.size)
    }

    @Test fun separateTouchMarksAndIntentionalBreaksArePreserved() {
        Prefs.stylusOnly = false
        Prefs.joinSeparateTouches = true
        fun separate(second: InkCanvasView.() -> Unit) {
            val view = canvas()
            view.touchLine(410f, 450f)
            val page = view.notebook!!.pages.single()
            val original = page.items.single()
            view.second()
            assertEquals(2, page.items.size)
            assertSame(original, page.items.first())
            view.undoAction()
            assertSame(original, page.items.single())
        }
        separate { touchLine(410f, 462f, 510f) }
        separate { touchLine(458f, 488f, 507f) }
        separate { touchLine(459f, 424f) }
        separate { touchLine(458f, 458f) }
        separate { touchLine(458f, 459.5f) }
        separate { touchLine(492f, 520f) }
        separate { time += 100; touchLine(458f, 490f) }
        separate {
            input(MotionEvent.ACTION_DOWN, 458f, pen = false)
            input(MotionEvent.ACTION_MOVE, 458f, pen = false, row = 506f)
            input(MotionEvent.ACTION_UP, 486f, pen = false)
        }
        separate { strokeWidth[0] += 1f; touchLine(458f, 488f) }
        separate { strokeColor[0] = Color.BLUE; touchLine(458f, 488f) }
        separate { tool = Tool.BALLPOINT; tool = Tool.PEN; touchLine(458f, 488f) }
        separate { undoAction(); redoAction(); touchLine(458f, 488f) }
        separate {
            notebook!!.pages.single().layerState = """{"current":"second","layers":{"second":{}}}"""
            touchLine(458f, 488f)
        }
        separate {
            input(MotionEvent.ACTION_DOWN, 458f, pen = false, major = 46f)
            input(MotionEvent.ACTION_UP, 490f, pen = false)
        }
        separate {
            input(MotionEvent.ACTION_DOWN, 458f, pen = false, device = 7)
            input(MotionEvent.ACTION_UP, 490f, pen = false, device = 7)
        }
        separate { Prefs.joinSeparateTouches = false; touchLine(458f, 488f) }
        separate { touchLine(458f, 488f) }
    }

    @Test fun otherInputAndCancelledContactCannotJoinOrChangeThePreviousLine() {
        Prefs.stylusOnly = false
        Prefs.joinSeparateTouches = true
        val view = canvas()
        val page = view.notebook!!.pages.single()
        view.touchLine(410f, 450f)
        val original = page.items.single()
        view.input(MotionEvent.ACTION_DOWN, 459f, pen = false)
        view.input(MotionEvent.ACTION_MOVE, 469f, pen = false)
        view.input(MotionEvent.ACTION_UP, 489f, pen = false, flags = MotionEvent.FLAG_CANCELED)
        assertSame(original, page.items.single())
        view.touchLine(459f, 489f)
        assertEquals(2, page.items.size)
        view.input(MotionEvent.ACTION_DOWN, 495f, pen = false)
        view.input(MotionEvent.ACTION_MOVE, 505f, pen = false)
        view.input(MotionEvent.ACTION_CANCEL, 520f, pen = false)
        assertEquals(2, page.items.size)
        view.touchLine(495f, 520f)
        assertEquals(3, page.items.size)
        view.input(MotionEvent.ACTION_DOWN, 530f)
        view.input(MotionEvent.ACTION_UP, 550f)
        view.input(MotionEvent.ACTION_DOWN, 557f)
        view.input(MotionEvent.ACTION_UP, 570f)
        assertEquals(5, page.items.size)
        view.tool = Tool.HIGHLIGHTER
        view.touchLine(575f, 601f)
        view.touchLine(610f, 650f)
        assertEquals(7, page.items.size)
    }

    @Test fun sparseDiagonalTouchSupportsUndoAndRespectsPinch() {
        Prefs.stylusOnly = false
        Prefs.joinSeparateTouches = true
        val view = canvas()
        val page = view.notebook!!.pages.single()
        view.input(MotionEvent.ACTION_DOWN, 450f, row = 440f, pen = false)
        view.input(MotionEvent.ACTION_UP, 480f, row = 470f, pen = false)
        view.input(MotionEvent.ACTION_DOWN, 488f, row = 478f, pen = false)
        view.input(MotionEvent.ACTION_UP, 500f, row = 490f, pen = false)
        val single = page.items.single() as Stroke
        assertEquals(4, single.count)
        view.pinchZoom(2f)
        assertSame(single, page.items.single())
        view.undoAction()
        assertTrue(page.items.isEmpty())
    }

    private fun minContrast(bitmap: Bitmap, from: Int, to: Int, y: Int): Int =
        (from..to).minOf { x -> (y - 2..y + 2).maxOf { 255 - Color.red(bitmap.getPixel(x, it)) } }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fineTouchInkRemainsVisibleWhileWritingAndAfterLift() {
        Prefs.stylusOnly = false
        val bitmap = Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888)
        val target = Canvas(bitmap)
        for (infinite in listOf(false, true)) {
            val view = canvas(infinite)
            view.notebook!!.pages.single().template = Template.BLANK
            view.pinchZoom(if (infinite) 0.16f else 0.35f)
            for (tool in listOf(Tool.PEN, Tool.BALLPOINT, Tool.PENCIL)) {
                val row = 140 + tool.ordinal * 8
                view.tool = tool
                view.strokeWidth[StrokeKind.valueOf(tool.name).ordinal] = 0.5f
                view.input(MotionEvent.ACTION_DOWN, 450f, pen = false, row = row.toFloat())
                view.input(MotionEvent.ACTION_MOVE, 550f, pen = false, row = row.toFloat())
                bitmap.eraseColor(Color.WHITE)
                view.drawOverlay(target)
                val live = minContrast(bitmap, 451, 549, row)
                bitmap.eraseColor(Color.WHITE)
                view.input(MotionEvent.ACTION_UP, 550f, pen = false, row = row.toFloat())
                view.draw(target)
                val saved = minContrast(bitmap, 451, 549, row)
                assertTrue("$tool at scale ${view.scale} live=$live saved=$saved", minOf(live, saved) >= 84)
                assertEquals(0.5f, (view.notebook!!.pages.single().items.last() as Stroke).width, 0f)
            }
        }
        bitmap.recycle()
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun customTouchInkCanBridgeAndUndoWithoutDroppingItsTip() {
        Prefs.stylusOnly = false
        Prefs.joinSeparateTouches = true
        val tip = com.inknote.app.model.StrokeTip(30, 90)
        PenFeel.save(listOf(PenFeel(StrokeKind.PEN, tip = tip, speed = 80)))
        val v = canvas()
        v.strokeWidth[0] = 6f
        v.touchLine(454f, 492f)
        v.input(MotionEvent.ACTION_DOWN, 508f, pen = false)
        v.input(MotionEvent.ACTION_MOVE, 527f, pen = false)
        val b = Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.WHITE)
        v.drawOverlay(Canvas(b))
        assertTrue(minContrast(b, 495, 505, 500) > 60)
        b.recycle()
        v.input(MotionEvent.ACTION_UP, 546f, pen = false)
        val p = v.notebook!!.pages.single()
        val stroke = p.items.single() as Stroke
        assertEquals(tip, stroke.tip)
        assertFalse(stroke.constantWidth)
        v.undoAction()
        assertTrue(p.items.isEmpty())
        v.redoAction()
        assertSame(stroke, p.items.single())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun gapIsVisibleDuringWritingOnlyAfterTheNewDirectionIsKnown() {
        Prefs.stylusOnly = false
        val frame = Bitmap.createBitmap(1000, 1000, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        val comparison = Bitmap.createBitmap(960, 388, Bitmap.Config.ARGB_8888)
        val proof = Canvas(comparison)
        proof.drawColor(0xfff3f7f7.toInt())
        val label = Paint(Paint.ANTI_ALIAS_FLAG)
        fun text(value: String, x: Int, y: Int, size: Float, tone: Int, bold: Boolean = false) {
            label.color = tone
            label.isFakeBoldText = bold
            label.textSize = size
            proof.drawText(value, x.toFloat(), y.toFloat(), label)
        }
        val ink = 0xff1d3543.toInt()
        val teal = 0xff0d706a.toInt()
        val dim = 0xff506874.toInt()
        text("快速画下划线", 32, 45, 25f, ink, true)
        text("模拟触摸   /   页面缩放 35%   /   局部放大", 596, 43, 17f, dim)
        label.color = Color.WHITE
        proof.drawRoundRect(24f, 72f, 936f, 366f, 18f, 18f, label)
        text("输入情形", 52, 115, 18f, dim)
        text("默认 · 抬笔分开", 319, 115, 18f, teal, true)
        text("手动开启跨笔接续", 657, 115, 18f, dim)
        text("抬笔 40 毫秒", 52, 176, 18f, ink)
        text("分两笔写「二」", 52, 250, 18f, ink)
        text("停顿 160 毫秒", 52, 324, 18f, ink)
        label.color = 0xffe1e9e9.toInt()
        for (y in listOf(135f, 206f, 280f)) proof.drawLine(52f, y, 908f, y, label)
        for (enabled in listOf(false, true)) {
            Prefs.joinSeparateTouches = enabled
            val view = canvas()
            view.pinchZoom(0.35f)
            val page = view.notebook!!.pages.single()
            page.template = Template.BLANK
            page.bgColor = Color.WHITE
            view.strokeWidth[0] = 5.5f
            view.strokeColor[0] = ink
            view.touchLine(454f, 492f, 120f)
            time += 24
            view.input(MotionEvent.ACTION_DOWN, 508f, row = 120f, pen = false)
            frame.eraseColor(Color.WHITE)
            view.drawOverlay(canvas)
            assertEquals(0, minContrast(frame, 495, 505, 120))
            view.input(MotionEvent.ACTION_MOVE, 527f, row = 120f, pen = false)
            frame.eraseColor(Color.WHITE)
            view.drawOverlay(canvas)
            assertEquals(enabled, minContrast(frame, 495, 505, 120) > 60)
            view.input(MotionEvent.ACTION_UP, 546f, row = 120f, pen = false)
            view.touchLine(477f, 523f, 164f)
            view.touchLine(465f, 535f, 176f)
            view.touchLine(454f, 492f, 220f)
            time += 144
            view.touchLine(508f, 546f, 220f)
            assertEquals(if (enabled) 5 else 6, page.items.size)
            frame.eraseColor(Color.WHITE)
            view.draw(canvas)
            assertEquals(enabled, minContrast(frame, 495, 505, 120) > 60)
            assertTrue(minContrast(frame, 495, 505, 220) < 20)
            val left = if (enabled) 562 else 213
            for ((i, cy) in listOf(120, 170, 220).withIndex()) {
                val y = 170 + 74 * i
                proof.drawBitmap(frame, Rect(444, cy - 10, 556, cy + 10),
                    Rect(left, y - 30, left + 336, y + 30), null)
            }
        }
        System.getenv("INKNOTE_PREVIEW_DIR")?.let { dir ->
            File(dir, "ink-comparison.png").outputStream().use {
                comparison.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        comparison.recycle()
        frame.recycle()
    }

    @Test @Config(qualifiers = "w1000dp-h1000dp-land-mdpi")
    fun pausingAtACornerLetsEveryPenContinueOrAcceptTheShapeOnLift() {
        val host = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
        val view = canvas(infinite = true)
        host.get().setContentView(view)
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        looper.idle()
        view.stylusOnlyOverride = false
        Prefs.holdToShape = true
        val page = view.notebook!!.pages.single()
        fun pause(pen: Boolean) {
            view.input(MotionEvent.ACTION_DOWN, 300f, pen = pen, force = .2f)
            view.input(MotionEvent.ACTION_MOVE, 330f, pen = pen, row = 502f, force = .4f)
            view.input(MotionEvent.ACTION_MOVE, 360f, pen = pen, force = .7f)
            view.input(MotionEvent.ACTION_MOVE, 390f, pen = pen, force = .92f)
            looper.idleFor(720, java.util.concurrent.TimeUnit.MILLISECONDS)
            time += 720L
        }
        try {
            for (kind in StrokeKind.entries) {
                view.tool = kind.tool
                pause(true)
                view.input(MotionEvent.ACTION_UP, 391f, row = 500f)
                val line = page.items.last() as Stroke
                assertTrue("$kind should snap on a stationary lift", line.count > 5)
                assertTrue(line.constantWidth)
                assertTrue((1 until line.count).all { line.points[it * 3 + 1] == line.points[1] })
                for (pen in listOf(true, false)) {
                    val oldSize = page.items.size
                    pause(pen)
                    if (pen) view.input(MotionEvent.ACTION_MOVE, 390f, row = 530f)
                    view.input(MotionEvent.ACTION_UP, 390f, row = 555f, pen = pen)
                    assertEquals(oldSize + 1, page.items.size)
                    val s = page.items.last() as Stroke
                    assertEquals(kind, s.kind)
                    assertEquals(if (pen) 6 else 5, s.count)
                    assertEquals(PenFeel(kind).tip, s.tip)
                    if (pen) assertEquals(.2f, s.points[2], 0f)
                    assertEquals(55f, (s.points[s.points.size - 2] - s.points[1]) * view.scale, .001f)
                    assertTrue(s.points[4] > s.points[1])
                    view.undoAction()
                    assertEquals(oldSize, page.items.size)
                }
            }
            view.tool = Tool.PEN
            pause(true)
            val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
            val pt = MotionEvent.PointerCoords().apply { x = 390f; y = 540f; pressure = .8f }
            val batch = MotionEvent.obtain(down, time + 4, MotionEvent.ACTION_MOVE, 1, arrayOf(props), arrayOf(pt),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
            pt.y = 500f
            batch.addBatch(time + 8, arrayOf(pt), 0)
            try { view.onTouchEvent(batch) } finally { batch.recycle() }
            view.input(MotionEvent.ACTION_UP, 390f)
            val retrace = page.items.last() as Stroke
            assertEquals(6, retrace.count)
            assertEquals(40f, (retrace.points[13] - retrace.points[1]) * view.scale, .001f)
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun pressureAndHistorySurviveBatchedInputAndLift() {
        checkPressureAndHistory(PenFeel(StrokeKind.PEN))
    }

    @Test fun pressureIsMappedOnceForAllSamplesAndCapturedAtDown() {
        val selected = PenFeel(StrokeKind.PEN, sensitivity = 87, light = 45, heavy = 94)
        PenFeel.save(listOf(selected))
        checkPressureAndHistory(selected)
        assertEquals(PenFeel(StrokeKind.PEN), PenFeel.load(StrokeKind.PEN))
    }

    private fun checkPressureAndHistory(feel: PenFeel) {
        val view = canvas()
        view.input(MotionEvent.ACTION_DOWN, 300f, force = 0.15f)
        if (feel.sensitivity != 50) PenFeel.save(listOf(PenFeel(StrokeKind.PEN)))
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
        val raw = floatArrayOf(0.15f, 0.4f, 0.8f, 0.8f)
        assertArrayEquals(FloatArray(4) { feel.penForce(raw[it]) }, FloatArray(4) { stroke.points[it * 3 + 2] }, 0.001f)
    }

    @Test fun touchSpeedIsOptionalAndUsesScreenMotionAtEveryZoomAndWidth() {
        fun write(zoom: Float, width: Float, speed: Int): FloatArray {
            val v = canvas()
            v.stylusOnlyOverride = false
            if (zoom != 1f) v.pinchZoom(zoom)
            v.strokeWidth[0] = width
            PenFeel.save(listOf(PenFeel(StrokeKind.PEN, sensitivity = 95, speed = speed)))
            v.input(MotionEvent.ACTION_DOWN, 400f, pen = false, force = .1f)
            v.input(MotionEvent.ACTION_MOVE, 402f, pen = false, force = .2f)
            v.input(MotionEvent.ACTION_MOVE, 468f, pen = false, force = 1f)
            v.input(MotionEvent.ACTION_UP, 482f, pen = false, force = 0f)
            val stroke = v.notebook!!.pages.single().items.single() as Stroke
            return FloatArray(stroke.count) { stroke.points[it * 3 + 2] }
        }
        assertArrayEquals(FloatArray(4) { .55f }, write(1f, 1f, 0), 0f)
        val force = write(1f, 2.4f, 90)
        assertTrue(force[1] > force[0] && force[1] > force[2])
        assertEquals(force[2], force.last(), 0f)
        for (zoom in listOf(.5f, 2f, 6f)) for (width in listOf(.5f, 10f)) {
            assertArrayEquals(force, write(zoom, width, 90), 0f)
        }
    }

    @Test fun defaultFilterReducesRepeatedSidewaysAndPressureJitterWithoutTrailingThePen() {
        val v = canvas()
        fun line(): FloatArray {
            v.input(MotionEvent.ACTION_DOWN, 320f, force = .5f)
            for (i in 1..40) {
                val sign = if (i % 2 == 0) 1 else -1
                v.input(MotionEvent.ACTION_MOVE, 320f + i * 4f, row = 500f + sign * .55f, force = .5f + sign * .1f)
            }
            v.input(MotionEvent.ACTION_UP, 484f)
            return (v.notebook!!.pages.single().items.last() as Stroke).points
        }
        val filtered = line()
        PenFeel.save(listOf(PenFeel(StrokeKind.PEN, penSmooth = 0)))
        val raw = line()
        fun deviation(points: FloatArray, channel: Int) =
            (1..40).sumOf { kotlin.math.abs(points[it * 3 + channel] - points[channel]).toDouble() }
        assertTrue(deviation(filtered, 1) < deviation(raw, 1) * .65)
        assertTrue(deviation(filtered, 2) < deviation(raw, 2) * .9)
        assertEquals(raw.size, filtered.size)
        assertEquals(raw.take(3), filtered.take(3))
        assertEquals(raw.takeLast(3), filtered.takeLast(3))
    }

    @Test fun slowStylusNoiseIsReducedButTightCornersReversalsAndPressureRampsAreKept() {
        val view = canvas()
        fun mark(x: Float, y: Float, pressure: Float): FloatArray {
            view.input(MotionEvent.ACTION_DOWN, 400f, row = 400f, force = .3f)
            view.input(MotionEvent.ACTION_MOVE, 402f, row = 400.5f, force = .8f)
            view.input(MotionEvent.ACTION_MOVE, x, row = y, force = pressure)
            view.input(MotionEvent.ACTION_UP, x, row = y, force = 0f)
            return (view.notebook!!.pages.single().items.last() as Stroke).points
        }
        val line = mark(404f, 400f, .3f)
        assertTrue((line[4] - line[1]) * view.scale in .25f.. .46f)
        assertTrue(line[5] in .5f.. .75f)
        assertEquals(.3f, line[2], 0f)
        assertEquals(.3f, line[8], 0f)
        assertEquals(4f, (line[6] - line[0]) * view.scale, .001f)
        assertEquals(line[1], line[7], .001f)
        for (point in listOf(mark(401.5f, 402.5f, 1f), mark(400f, 400f, 1f))) {
            assertEquals(2f, (point[3] - point[0]) * view.scale, .001f)
            assertEquals(.5f, (point[4] - point[1]) * view.scale, .001f)
            assertEquals(.8f, point[5], 0f)
        }
        PenFeel.save(listOf(PenFeel(StrokeKind.PEN, penSmooth = 0)))
        val raw = mark(404f, 400f, .3f)
        assertEquals(.5f, (raw[4] - raw[1]) * view.scale, .001f)
        assertEquals(.8f, raw[5], 0f)
    }

    @Test fun stylusSmoothingKeepsTheEndpointsAndCanBeDisabled() {
        val v = canvas()
        fun stroke(amount: Int): Stroke {
            PenFeel.save(listOf(PenFeel(StrokeKind.PEN, pressure = false, penSmooth = amount)))
            v.input(MotionEvent.ACTION_DOWN, 320f, row = 500f, force = .1f)
            v.input(MotionEvent.ACTION_MOVE, 330f, row = 501f, force = .9f)
            v.input(MotionEvent.ACTION_UP, 340f, row = 500f, force = 0f)
            return v.notebook!!.pages.single().items.last() as Stroke
        }
        val raw = stroke(0)
        val smooth = stroke(95)
        assertTrue(smooth.constantWidth)
        assertEquals(.55f, smooth.points[2], 0f)
        assertTrue(smooth.points[4] < raw.points[4])
        for (i in raw.points.indices) if (i != 4) assertEquals(raw.points[i], smooth.points[i], 0f)
    }

    @Test fun differentZoomMovePreservesOffCenterGripAndDoesNotOverwriteACollision() {
        val source = canvas(true)
        val target = canvas(true)
        fun document(view: InkCanvasView, id: String, text: String): java.io.File {
            val directory = view.context.cacheDir.resolve(id).apply { mkdirs() }
            view.setDocument(view.notebook!!,directory,null)
            return directory.resolve("crop_same.png").apply { writeText(text) }
        }
        val first = document(source,"leftDrag","original")
        val collision = document(target,"rightDrag","different")
        target.pinchZoom(2f)
        assertTrue(source.insertImage(first.name,200,100))
        val original = source.selection!!
        val grip = android.graphics.PointF(.25f,.6f)
        val at = android.graphics.PointF(500f,510f)
        assertTrue(source.moveSelectionTo(target, original, at, grip) {})
        val selected = target.selection!!
        val hit = target.selectionScreenRect(selected)
        assertEquals(at.x,hit.left + grip.x*hit.width(),.01f)
        assertEquals(at.y,hit.top + grip.y*hit.height(),.01f)
        val img = selected.items.single() as com.inknote.app.model.ImageItem
        assertEquals("different",collision.readText())
        assertEquals("original",target.dir!!.resolve(img.fileName).readText())
        assertEquals(original.items.single().uid,img.uid)
        target.undoAction()
        assertSame(original.items.single(),source.notebook!!.pages.single().items.single())
    }

    @Test fun movingAnExcerptAcrossCellsUndoRedoAndRemovalKeepTheIndexCurrent() {
        val view = canvas(true)
        val page = view.notebook!!.pages.single()
        repeat(1600) { i ->
            page.items.add(Stroke(StrokeKind.PEN,Color.BLUE,2f,floatArrayOf(i*25f,50f,1f)))
        }
        val left = RectF(-4100f,0f,-3650f,350f)
        val right = RectF(4100f,0f,4450f,350f)
        val original = ImageItem("crop_index.png",RectF(left))
        val moved = ImageItem(original.fileName,RectF(right))
        page.items.add(718,original)
        val order = page.items.map { it.uid }
        fun verify(expected: ImageItem) {
            assertSame(expected,page.items[718])
            assertEquals(order,page.items.map { it.uid })
            for (area in listOf(left,right,right,left)) {
                val hits = page.candidates(area)
                assertTrue(hits.size < 100)
                assertEquals(page.items.filter { RectF.intersects(it.bounds,area) },
                    hits.filter { RectF.intersects(it.bounds,area) })
            }
        }
        verify(original)
        assertTrue(view.replaceItem(0,original,moved))
        verify(moved)
        assertFalse(view.replaceItem(0,original,moved))
        view.undoAction()
        verify(original)
        view.redoAction()
        verify(moved)
        view.setMeta(0,moved,"tag")
        val tagged = view.selection!!.items.single() as ImageItem
        verify(tagged)
        view.deleteSelection()
        assertTrue(page.candidates(right).none { it is ImageItem })
        view.undoAction()
        verify(tagged)
        view.undoAction()
        verify(moved)
        view.undoAction()
        verify(original)
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun sizingMixedTextKeepsInkIdsAndMetadataAndReflowsTheSelection() {
        val v = canvas(true)
        val p = v.notebook!!.pages.single()
        p.layerState = """{"current":"work","layers":{"work":{},"base":{}}}"""
        val first = TextItem("换行测试换行测试", 10f, 10f, 110f, 13f, Color.RED)
        first.meta = """{"question":"内容"}"""
        val second = TextItem("另一段文字", 160f, 20f, 95f, 18f, Color.BLUE)
        val ink = Stroke(StrokeKind.PEN, Color.BLACK, 2f, floatArrayOf(15f,20f,.4f,22f,36f,.8f))
        InkCanvasView.clipboard = listOf(first, ink, second)
        try { assertTrue(v.paste(0, 200f, 240f)) } finally { InkCanvasView.clearClipboard() }
        val before = p.items.toList()
        val originalBounds = RectF(v.selection!!.bounds)
        val edit = v.beginSizing()!!
        assertTrue(edit.isText && edit.mixedSizes)
        v.previewSizing(edit, 18f)
        v.previewSizing(edit, 36f)
        assertEquals(before, p.items)
        v.finishSizing(edit, true)
        assertSame(before[1], p.items[1])
        assertEquals(before.map { it.uid }, p.items.map { it.uid })
        assertEquals(first.meta, p.items.first().meta)
        for (i in listOf(0, 2)) {
            val old = before[i] as TextItem
            val item = p.items[i] as TextItem
            assertEquals(36f, item.fontSize, 0f)
            assertEquals(old.color, item.color)
            assertEquals(old.boxWidth, item.boxWidth, 0f)
            assertEquals(old.layer, item.layer)
            assertEquals(old.x, item.x, 0f)
            assertEquals(old.y, item.y, 0f)
            assertNotNull(item.cachedLayout)
        }
        assertTrue(v.selection!!.bounds.height() > originalBounds.height())
        v.undoAction()
        assertEquals(before, p.items)
    }

    private fun InkCanvasView.pasteInk(vararg strokes: Stroke) {
        InkCanvasView.clipboard = strokes.toList()
        try { assertTrue(paste(0, 120f, 60f)) } finally { InkCanvasView.clearClipboard() }
    }

    @Test fun sizingInkSetsOneAbsoluteWidthAndPreservesGeometryAndPressure() {
        val v = canvas()
        val page = v.notebook!!.pages.single()
        page.layerState = """{"current":"work","layers":{"work":{},"base":{}}}"""
        val pen = Stroke(StrokeKind.PEN, Color.BLACK, .7f, floatArrayOf(10f,20f,.4f,35f,25f,.8f,60f,30f,.9f))
        pen.meta = com.inknote.app.model.StrokeTip(30, 90).metadata
        pen.layer = "work"
        val pencil = Stroke(StrokeKind.PENCIL, Color.BLUE, 2.4f, floatArrayOf(30f,60f,.3f,90f,70f,.6f))
        pencil.meta = """{"wrongQuestion":{"question":"连续性"}}"""
        v.pasteInk(pen, pencil)
        val before = page.items.map { it as Stroke }
        val points = before.map { it.points.copyOf() }
        val version = page.version
        val edit = v.beginSizing()!!
        assertFalse(edit.isText)
        assertTrue(edit.mixedSizes)
        v.previewSizing(edit, .7f)
        v.previewSizing(edit, 1.5f)
        assertEquals(before, page.items)
        assertEquals(version, page.version)
        v.finishSizing(edit, true)
        val after = v.selection!!.items.map { it as Stroke }
        assertEquals(after, page.items)
        assertEquals(version + 1, page.version)
        assertEquals(before.map { it.uid }, after.map { it.uid })
        for (i in before.indices) {
            val old = before[i]
            val changed = after[i]
            assertEquals(1.5f, changed.width, 0f)
            assertSame(old.points, changed.points)
            assertArrayEquals(points[i], changed.points, 0f)
            assertEquals(old.color, changed.color)
            assertEquals(old.kind, changed.kind)
            assertEquals(old.layer, changed.layer)
            assertEquals(old.meta, changed.meta)
            assertEquals(old.tip, changed.tip)
        }
        v.undoAction()
        assertEquals(before, page.items)
        assertEquals(listOf(.7f, 2.4f), before.map { it.width })
        v.redoAction()
        assertEquals(after, page.items)
    }

    @Test fun sizingNewPensKeepsNibAndPressureAcrossWideAndFineWidths() {
        for (kind in listOf(StrokeKind.BRUSH, StrokeKind.CHISEL, StrokeKind.DASHED)) {
            val v = canvas()
            val points = floatArrayOf(12f, 17f, .2f, 27f, 40f, .9f, 82f, 41f, .3f)
            val mark = Stroke(kind, Color.BLUE, kind.defaultWidths[2], points)
            mark.meta = PenFeel(kind).tip.metadata
            v.pasteInk(mark)
            for (width in listOf(kind.maxWidth, .7f, 1.5f)) {
                val edit = v.beginSizing()!!
                assertEquals(kind.maxWidth, edit.maximum, 0f)
                v.previewSizing(edit, width)
                v.finishSizing(edit, true)
                val stroke = v.notebook!!.pages.single().items.single() as Stroke
                assertEquals(width, stroke.width, 0f)
                assertEquals(kind, stroke.kind)
                assertEquals(mark.tip, stroke.tip)
                assertEquals(.9f, stroke.points[5], 0f)
            }
        }
    }

    @Test fun cancellingOrReturningToOriginalInkWidthDoesNotCreateAnEdit() {
        val v = canvas(true)
        v.pasteInk(Stroke(StrokeKind.BALLPOINT, Color.BLACK, .7f, floatArrayOf(12f,17f,1f)))
        val page = v.notebook!!.pages.single()
        val original = page.items.single()
        val version = page.version
        for (apply in listOf(false, true)) {
            val edit = v.beginSizing()!!
            assertFalse(edit.mixedSizes)
            v.previewSizing(edit, 1.5f)
            if (apply) v.previewSizing(edit, .7f)
            v.finishSizing(edit, apply)
            assertSame(original, page.items.single())
            assertEquals(version, page.version)
        }
        v.undoAction()
        assertTrue(page.items.isEmpty())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun previewOfWiderInkRebuildsPressureOutlineAndMatchesCommittedStroke() {
        val v = canvas()
        v.pasteInk(Stroke(StrokeKind.PEN, Color.BLACK, .7f,
            floatArrayOf(0f,10f,.2f,40f,18f,.6f,80f,14f,1f,140f,20f,.35f)))
        val page = v.notebook!!.pages.single()
        val old = page.items.single() as Stroke
        val minimum = PageRenderer.minimumScreenWidth(1f)
        val preview = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        val expected = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
        try {
            PageRenderer.drawStroke(Canvas(expected), old, minInkWidth = minimum)
            val oldPath = StrokeBuilder.pathFor(old, minimum)
            val edit = v.beginSizing()!!
            assertEquals(.7f, edit.initial, 0f)
            v.previewSizing(edit, 1.5f)
            edit.draw(Canvas(preview), 1f)
            assertFalse(preview.sameAs(expected))
            v.previewSizing(edit, 4.5f)
            preview.eraseColor(Color.TRANSPARENT)
            val frame = edit.draw(Canvas(preview), 1f)
            assertSame(old, page.items.single())
            val fresh = Stroke(old.kind, old.color, 4.5f, old.points)
            expected.eraseColor(Color.TRANSPARENT)
            PageRenderer.drawStroke(Canvas(expected), fresh, minInkWidth = minimum)
            assertTrue(expected.sameAs(preview))
            assertEquals(fresh.bounds, frame)
            val previewed = edit.applyTo(old)
            v.finishSizing(edit, true)
            val committed = page.items.single() as Stroke
            assertSame(previewed, committed)
            assertNotSame(oldPath, StrokeBuilder.pathFor(committed, minimum))
            expected.eraseColor(Color.TRANSPARENT)
            PageRenderer.drawStroke(Canvas(expected), committed, minInkWidth = minimum)
            assertTrue(expected.sameAs(preview))
        } finally {
            expected.recycle()
            preview.recycle()
        }
    }

    @Test fun staleLockedAndReadOnlySelectionsCannotCommitASizePreview() {
        for (state in listOf("readOnly", "locked", "deselected", "replaced")) {
            val v = canvas()
            v.pasteText("内容", 16f, Color.RED)
            val page = v.notebook!!.pages.first()
            val edit = v.beginSizing()!!
            v.previewSizing(edit, 32f)
            when (state) {
                "readOnly" -> v.readOnly = true
                "locked" -> page.layerState = """{"layers":{"base":{"locked":true}}}"""
                "deselected" -> v.clearSelection()
                else -> page.items[0] = TextItem("更新", 12f, 10f, 90f, 17f, Color.BLUE)
            }
            val previous = page.items.single()
            v.finishSizing(edit, true)
            assertSame(previous, page.items.single())
            if (state != "replaced") assertNull(v.beginSizing())
        }
    }

    @Test fun recolorLargeSelectionPreservesOrderVisibilityAndUndo() {
        val view = canvas(true)
        val page = view.notebook!!.pages.single()
        page.layerState = """{"current":"ink","layers":{"ink":{},"base":{}}}"""
        repeat(1000) { i ->
            page.items.add(Stroke(StrokeKind.PEN,Color.BLACK,2f,floatArrayOf(i*30f,20f,1f)))
        }
        val region = android.graphics.RectF(-300f,-100f,300f,150f)
        page.candidates(region)
        InkCanvasView.clipboard = page.items.take(80)
        try { assertTrue(view.paste(0,0f,0f)) } finally { InkCanvasView.clearClipboard() }
        val before = page.items.toList()
        val ids = before.map { it.uid }
        view.recolorSelection(Color.BLUE)
        assertEquals(ids,page.items.map { it.uid })
        assertTrue(page.items.take(1000).all { it.layer == "base" && (it as Stroke).color == Color.BLACK })
        assertTrue(page.items.takeLast(80).all { it.layer == "ink" && (it as Stroke).color == Color.BLUE })
        assertTrue(page.candidates(region).any { (it as Stroke).color == Color.BLUE })
        view.undoAction()
        assertEquals(before, page.items)
        assertTrue(page.candidates(region).none { (it as Stroke).color == Color.BLUE })
        view.redoAction()
        assertEquals(ids, page.items.map { it.uid })
        assertTrue(page.candidates(region).any { (it as Stroke).color == Color.BLUE })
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
        time += 600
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
        PenFeel.save(listOf(PenFeel(StrokeKind.PEN, penSmooth = 0)))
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
