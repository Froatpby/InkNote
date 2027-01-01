package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import com.inknote.app.App
import com.inknote.app.model.LayoutMode
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import com.inknote.app.model.PageItem
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.Template
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DenseInkTest {
    private fun line(x: Float, y: Float, color: Int = Color.BLUE, length: Float = 15f) =
        Stroke(StrokeKind.BALLPOINT, color, 4f, floatArrayOf(x,y,1f,x+length,y,1f))

    private fun sheet() = Page(width = 900f, height = 600f, template = Template.BLANK).apply {
        repeat(1024) { items.add(line(it % 32 * 26f, 10f + it / 32 * 5f)) }
    }

    @Test fun ordinaryPagePreservesOrderAndSpatialIndexThroughJoinUndoAndRedo() {
        val page = sheet()
        val area = RectF(400f,260f,420f,280f)
        val a = line(390f,270f)
        val b = line(401f,272f)
        fun verify() {
            val hits = page.candidates(area)
            assertTrue(hits.size < 100)
            assertEquals(page.items.filter { RectF.intersects(area,it.bounds) },
                hits.filter { RectF.intersects(area,it.bounds) })
        }
        verify()
        for (s in listOf(a,b)) {
            page.items.add(s)
            page.touchStroke(page.items.lastIndex)
            verify()
        }
        val last = page.items.lastIndex
        val joined = line(401f,272f,Color.RED,370f)
        page.items[last] = joined
        page.touchStroke(last,b)
        verify()
        val far = RectF(765f,268f,775f,276f)
        assertTrue(joined in page.candidates(far))
        page.items.removeAt(last)
        page.touchStroke(last,joined)
        verify()
        assertFalse(joined in page.candidates(far))
        page.items.add(joined)
        page.touchStroke(last)
        verify()
        assertTrue(joined in page.candidates(far))
    }

    @Test fun adjacentPagesUnderTheEraserAreOneUndoableChange() {
        for (mode in listOf(LayoutMode.VERTICAL,LayoutMode.HORIZONTAL_DOUBLE)) {
            val vertical = mode == LayoutMode.VERTICAL
            val a = Page(width = 500f,height = 340f, template = Template.BLANK)
            val b = a.blankCopy()
            a.items.add(if (vertical) line(245f,338f) else line(493f,170f,length = 5f))
            b.items.add(if (vertical) line(245f,2f) else line(2f,170f,length = 5f))
            val view = InkCanvasView(App.instance).apply {
                layout(0,0,860,1000)
                setDocument(Notebook("edges","edges",arrayListOf(a,b),layoutMode = mode),context.cacheDir,null)
                stylusOnlyOverride = false
                tool = Tool.ERASER
                eraserPartial = false
                eraserSizeDp = 25f
            }
            val left = view.selectionScreenRect(InkCanvasView.Selection(0,a.items))
            val right = view.selectionScreenRect(InkCanvasView.Selection(1,b.items))
            val x = (left.centerX()+right.centerX())/2f
            val y = (left.centerY()+right.centerY())/2f
            assertTrue(x in 0f..860f && y in 0f..1000f)
            for (what in listOf(MotionEvent.ACTION_DOWN,MotionEvent.ACTION_UP)) {
                val e = MotionEvent.obtain(2000L,2000L+what*16,what,x,y,0)
                try { assertTrue(view.dispatchTouchEvent(e)) } finally { e.recycle() }
            }
            assertTrue("$mode",a.items.isEmpty() && b.items.isEmpty())
            view.undoAction()
            assertEquals(1,a.items.size)
            assertEquals(1,b.items.size)
            view.redoAction()
            assertTrue(a.items.isEmpty() && b.items.isEmpty())
        }
    }

    @Test fun clippedPageAndUpdatedPdfMatchAcrossTileSeams() {
        val page = sheet()
        page.pdfIndex = 0
        val cache = OverviewTiles {}
        val pixels = Bitmap.createBitmap(1000,740,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(pixels)
        fun draw(preview: PdfPages.Preview?, omit: Set<PageItem>? = null) {
            pixels.eraseColor(Color.MAGENTA)
            assertTrue(cache.draw(canvas,page,null,omit,Color.WHITE,1000,740,20f,30f,1f,false,preview=preview))
            assertEquals(Color.MAGENTA,pixels.getPixel(19,290))
            assertEquals(Color.MAGENTA,pixels.getPixel(920,290))
            assertEquals(Color.MAGENTA,pixels.getPixel(490,630))
            assertEquals(1,canvas.saveCount)
        }
        draw(null)
        assertEquals(Color.WHITE,pixels.getPixel(532,290))
        val source = Bitmap.createBitmap(90,60,Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.CYAN)
        val pdf = PdfPages.Preview(0,90,source)
        draw(pdf)
        val cross = line(420f,260f,Color.RED,190f)
        val i = page.items.size
        page.items.add(cross)
        val before = page.version
        page.touchStroke(i)
        cache.strokeChanged(page,before,i)
        draw(pdf)
        for (x in 528..536) assertEquals(Color.RED,pixels.getPixel(x,290))
        draw(pdf,setOf(cross))
        for (x in 528..536) assertEquals(Color.CYAN,pixels.getPixel(x,290))
        draw(pdf)
        for (x in 528..536) assertEquals(Color.RED,pixels.getPixel(x,290))
        cache.clear()
        source.recycle()
        pixels.recycle()
    }

    @Test fun resizingReusesVisibleTilesAndRebuildsAtTheFinalScale() {
        val page = sheet()
        val stroke = page.items[3] as Stroke
        val tiles = OverviewTiles {}
        val bitmap = Bitmap.createBitmap(900,700,Bitmap.Config.ARGB_8888)
        val c = Canvas(bitmap)
        fun draw(w: Int, scale: Float, moving: Boolean) {
            assertTrue(tiles.draw(c,page,null,null,Color.WHITE,w,600,0f,0f,scale,moving))
        }
        draw(720,1f,false)
        assertNotNull(stroke.cachedPath)
        stroke.cachedPath = null
        draw(770,1.05f,true)
        draw(820,1.1f,true)
        assertNull(stroke.cachedPath)
        draw(820,1.1f,false)
        assertNotNull(stroke.cachedPath)
        assertEquals(Color.BLUE,bitmap.getPixel(90,11))
        tiles.clear()
        bitmap.recycle()
    }

    @Test fun incrementalEditsMatchColdTilesThroughBatchUndoAndErasure() {
        val page = sheet().apply { template = Template.GRID }
        val cache = OverviewTiles {}
        val live = Bitmap.createBitmap(900,600,Bitmap.Config.ARGB_8888)
        val reference = Bitmap.createBitmap(900,600,Bitmap.Config.ARGB_8888)
        fun paint(tiles: OverviewTiles, target: Bitmap) {
            assertTrue(tiles.draw(Canvas(target),page,null,null,page.bgColor,900,600,0f,0f,1f,false))
        }
        fun compare() {
            paint(cache,live)
            val fresh = OverviewTiles {}
            paint(fresh,reference)
            fresh.clear()
            if (live.sameAs(reference)) return
            val actual = IntArray(900*600)
            val expected = IntArray(actual.size)
            live.getPixels(actual,0,900,0,0,900,600)
            reference.getPixels(expected,0,900,0,0,900,600)
            var different = 0
            var peak = 0
            for (i in actual.indices) {
                if (actual[i] == expected[i]) continue
                different++
                for (shift in 0..24 step 8) {
                    val a = (actual[i] ushr shift) and 255
                    val b = (expected[i] ushr shift) and 255
                    peak = maxOf(peak,kotlin.math.abs(a-b))
                }
            }
            assertTrue("Version ${page.version}, $different different pixels, peak $peak",
                different <= 32 && peak <= 24)
        }
        compare()
        repeat(70) { n ->
            val y = 210f + n * 4f
            val stroke = line(496f,y,Color.RED,if (n%2==0) 55f else 10f)
            val old = page.version
            page.items.add(stroke)
            page.touchStroke(page.items.lastIndex)
            cache.strokeChanged(page,old,page.items.lastIndex)
            paint(cache,live)
        }
        compare()
        repeat(10) {
            val old = page.version
            val i = page.items.lastIndex
            val previous = page.items.removeAt(i) as Stroke
            page.touchStroke(i,previous)
            cache.strokeChanged(page,old,i,previous)
            compare()
        }
        val old = page.version
        val count = page.items.size
        val removed = page.items.removeAt(3)
        page.touch()
        cache.erased(page,old,count,removed.bounds)
        compare()
        cache.clear()
        live.recycle()
        reference.recycle()
    }
}
