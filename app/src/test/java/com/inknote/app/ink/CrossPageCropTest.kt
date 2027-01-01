package com.inknote.app.ink

import android.app.Activity
import android.graphics.RectF
import android.os.Looper
import android.view.MotionEvent
import android.view.ViewGroup
import com.inknote.app.App
import com.inknote.app.model.ImageItem
import com.inknote.app.model.LayoutMode
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "mdpi")
class CrossPageCropTest {
    private val captures = mutableListOf<List<Pair<Int, RectF>>>()
    private val collector = object : InkCanvasView.Listener {
        override fun onCropRegions(regions: List<Pair<Int, RectF>>): Boolean {
            captures.add(regions)
            return true
        }
    }

    private fun canvas(mode: LayoutMode, vararg pages: Page) = InkCanvasView(App.instance).apply {
        if (mode == LayoutMode.VERTICAL) layout(0, 0, 748, 1200) else layout(0, 0, 1400, 668)
        setDocument(Notebook("crop", "跨页", arrayListOf(*pages), layoutMode = mode), context.cacheDir, null)
        readOnly = true
        cropCaptureMode = true
        listener = collector
    }

    private fun InkCanvasView.sheet(index: Int): RectF {
        val page = notebook!!.pages[index]
        val item = ImageItem("bounds", RectF(0f, 0f, page.width, page.height))
        return selectionScreenRect(InkCanvasView.Selection(index, listOf(item)))
    }

    private fun InkCanvasView.send(action: Int, at: Long, x: Float, y: Float) {
        val e = MotionEvent.obtain(1000L, at, action, x, y, 0)
        try { assertTrue(onTouchEvent(e)) } finally { e.recycle() }
    }

    private fun InkCanvasView.drag(x: Float, y: Float, endX: Float, endY: Float) {
        send(MotionEvent.ACTION_DOWN, 1000, x, y)
        send(MotionEvent.ACTION_MOVE, 1020, (x + endX) / 2, (y + endY) / 2)
        send(MotionEvent.ACTION_UP, 1040, endX, endY)
    }

    @Test fun statusFollowsThePaperWhileDraggingAndResizingAndIgnoresSlivers() {
        val view = canvas(LayoutMode.VERTICAL, *Array(2) { Page(width = 720f, height = 240f) })
        val top = view.sheet(0).bottom - 60f
        val second = view.sheet(1).top
        view.send(MotionEvent.ACTION_DOWN, 1000, 100f, top)
        view.send(MotionEvent.ACTION_MOVE, 1020, 600f, second - 4f)
        assertEquals(0, view.cropStatus!!.last)
        view.send(MotionEvent.ACTION_MOVE, 1030, 600f, second + 3f)
        assertEquals(0, view.cropStatus!!.last)
        view.send(MotionEvent.ACTION_MOVE, 1040, 600f, second + 65f)
        assertEquals(InkCanvasView.CropStatus(0,1,false,false), view.cropStatus)
        assertTrue(captures.isEmpty())
        view.send(MotionEvent.ACTION_UP, 1060, 600f, second + 65f)
        view.drag(350f, second + 65f, 350f, top + 40f)
        assertEquals(0, view.cropStatus!!.last)
        assertTrue(view.confirmCropCapture())
        assertEquals(0, captures.single().single().first)
        assertNull(view.cropStatus)
    }

    @Test fun separateSelectionsSurvivePageFlipAndRetainIndependentWidthsInReadingOrder() {
        val view = canvas(LayoutMode.VERTICAL, *Array(3) { Page(width = 720f, height = 1500f) })
        fun select(index: Int, area: RectF) {
            view.scrollToPage(index)
            val page = view.sheet(index)
            view.drag(page.left + area.left, page.top + area.top, page.left + area.right, page.top + area.bottom)
        }
        val first = RectF(40f, 950f, 490f, 1030f)
        val second = RectF(150f, 100f, 320f, 180f)
        select(1, second)
        select(0, first)
        assertEquals(InkCanvasView.CropStatus(0,1,true,false), view.cropStatus)
        val revised = RectF(70f, 700f, 420f, 800f)
        select(0, revised)
        assertTrue(view.confirmCropCapture())
        assertEquals(listOf(0 to revised, 1 to second), captures.single())
        select(0, first)
        select(1, second)
        view.keepCurrentCropOnly()
        assertTrue(view.confirmCropCapture())
        assertEquals(listOf(1 to second), captures.last())
        select(0, first)
        select(2, second)
        assertTrue(view.confirmCropCapture())
        assertEquals(listOf(2 to second), captures.last())
        select(0, first)
        view.cropCaptureMode = false
        view.cropCaptureMode = true
        select(1, second)
        assertTrue(view.confirmCropCapture())
        assertEquals(listOf(1 to second), captures.last())
    }

    @Test fun eitherBoxCanBeAdjustedAndCancelRestoresBoth() {
        val view = canvas(LayoutMode.VERTICAL, *Array(2) { Page(width = 720f, height = 240f) })
        fun select(index: Int, rect: RectF) {
            val page = view.sheet(index)
            view.drag(page.left + rect.left, page.top + rect.top, page.left + rect.right, page.top + rect.bottom)
        }
        select(0, RectF(100f,120f,450f,190f))
        select(1, RectF(120f,20f,480f,90f))
        val first = view.sheet(0)
        val second = view.sheet(1)
        view.drag(first.left + 450f, first.top + 190f, first.left + 520f, first.top + 210f)
        view.send(MotionEvent.ACTION_DOWN, 1100, second.left + 120f, second.top + 20f)
        view.send(MotionEvent.ACTION_MOVE, 1120, second.left + 70f, second.top + 10f)
        view.send(MotionEvent.ACTION_CANCEL, 1140, second.left + 70f, second.top + 10f)
        assertTrue(view.cropStatus!!.separate)
        assertTrue(view.confirmCropCapture())
        assertEquals(listOf(0 to RectF(100f,120f,520f,210f), 1 to RectF(120f,20f,480f,90f)), captures.single())
    }

    @Test @Config(qualifiers = "w800dp-h1500dp-port-mdpi")
    fun edgeDwellRevealsNextPageAndReleaseOrCancelStopsScrolling() {
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        val view = canvas(LayoutMode.VERTICAL, *Array(3) { Page(width = 720f, height = 1020f) })
        val main = shadowOf(Looper.getMainLooper())
        try {
            host.get().setContentView(view, ViewGroup.LayoutParams(748,1000))
            main.idle()
            ShadowChoreographer.setPaused(true)
            fun advanceFrames(count: Int) = repeat(count) { main.idleFor(16, TimeUnit.MILLISECONDS) }
            view.scrollToPage(0)
            val atEdge = view.height - 5f
            val before = view.sheet(1).top
            assertTrue(before > view.height)
            view.send(MotionEvent.ACTION_DOWN, 1000, 100f, 910f)
            view.send(MotionEvent.ACTION_MOVE, 1020, 520f, atEdge)
            main.idleFor(90,TimeUnit.MILLISECONDS)
            assertEquals(before, view.sheet(1).top, .01f)
            advanceFrames(25)
            val revealed = view.sheet(1).top
            assertTrue("$revealed vs $atEdge", revealed < atEdge - 20f)
            assertEquals(InkCanvasView.CropStatus(0,1,false,false), view.cropStatus)
            view.send(MotionEvent.ACTION_UP, 1520, 520f, atEdge)
            advanceFrames(19)
            assertEquals(revealed, view.sheet(1).top, .01f)
            view.send(MotionEvent.ACTION_DOWN, 1900, 310f, atEdge)
            view.send(MotionEvent.ACTION_MOVE, 1920, 310f, atEdge + 12f)
            advanceFrames(19)
            val afterResize = view.sheet(1).top
            assertTrue("edge=$atEdge, page2 before=$before afterDrag=$revealed afterResize=$afterResize", afterResize < revealed)
            view.send(MotionEvent.ACTION_CANCEL, 2250, 310f, atEdge + 12f)
            advanceFrames(19)
            assertEquals(afterResize, view.sheet(1).top, .01f)
            assertTrue(view.confirmCropCapture())
            assertEquals(898f, captures.single()[0].second.top, .1f)
            assertEquals(atEdge - revealed, captures.single()[1].second.bottom, .1f)
        } finally {
            ShadowChoreographer.setPaused(false)
            host.pause().stop().destroy()
        }
    }

    @Test fun oneFrameAcrossUnequalPagesOmitsTheGapAndKeepsReadingOrder() {
        val view = canvas(LayoutMode.VERTICAL,
            Page(width = 720f, height = 240f), Page(width = 600f, height = 240f))
        val a = view.sheet(0)
        val b = view.sheet(1)
        assertTrue(b.top > a.bottom)
        view.drag(a.left + 32f, a.bottom - 80f, a.left + 624f, b.top + 80f)
        assertTrue(view.confirmCropCapture())
        view.drag(a.left + 624f, b.top + 80f, a.left + 32f, a.bottom - 80f)
        assertTrue(view.confirmCropCapture())
        val expected = listOf(0 to RectF(32f, 160f, 624f, 240f), 1 to RectF(0f, 0f, 564f, 80f))
        assertEquals(listOf(expected, expected), captures)
        assertFalse(view.confirmCropCapture())
    }

    @Test fun sidewaysDragAcrossHorizontalPagesAndSpreadsClipsBothSides() {
        for (mode in listOf(LayoutMode.HORIZONTAL_SINGLE, LayoutMode.HORIZONTAL_DOUBLE)) {
            val view = canvas(mode, Page(width = 320f, height = 640f), Page(width = 320f, height = 560f))
            val a = view.sheet(0)
            val b = view.sheet(1)
            assertTrue(b.left > a.right)
            view.drag(b.left + 100f, b.top + 190f, a.right - 100f, a.top + 10f)
            assertTrue(view.confirmCropCapture())
            assertEquals(listOf(0 to RectF(220f, 10f, 320f, 230f), 1 to RectF(0f, 0f, 100f, 190f)), captures.last())
        }
    }

    @Test fun tooManyPagesAndUnsupportedTargetsKeepTheFrameForAdjustment() {
        val view = canvas(LayoutMode.VERTICAL, *Array(3) { Page(width = 720f, height = 240f) })
        val top = view.sheet(0).top + 25f
        val bottom = view.sheet(2).bottom - 25f
        view.drag(100f, top, 600f, bottom)
        assertTrue(view.cropStatus!!.tooMany)
        var message = ""
        assertFalse(view.confirmCropCapture { message = it })
        assertTrue(message.contains("两页"))
        assertTrue(captures.isEmpty())
        view.drag(600f, bottom, 600f, view.sheet(1).bottom - 25f)
        view.listener = object : InkCanvasView.Listener {
            override fun onCropCaptured(pageIndex: Int, pageRect: RectF) = fail("不得丢失第二段")
        }
        assertFalse(view.confirmCropCapture { message = it })
        assertTrue(message.contains("单页"))
        view.listener = collector
        assertTrue(view.confirmCropCapture())
        assertEquals(listOf(0, 1), captures.single().map { it.first })
    }

    @Test fun changingWhichPaneTracksReadingPositionUsesItsCurrentPageImmediately() {
        val view = canvas(LayoutMode.VERTICAL, *Array(3) { Page(width = 720f, height = 900f) })
        view.trackNotebookPage(false)
        view.scrollToPage(2)
        assertEquals(0, view.notebook!!.lastPage)
        view.trackNotebookPage(true)
        assertEquals(2, view.notebook!!.lastPage)
        view.scrollToPage(1)
        assertEquals(1, view.notebook!!.lastPage)
    }
}
