package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import com.inknote.app.App
import com.inknote.app.data.Exporter
import com.inknote.app.model.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverviewTilesTest {
    private val tiles = OverviewTiles {}
    private val page = Page(isInfinite = true,template = Template.BLANK)
    private val output = Bitmap.createBitmap(960,620,Bitmap.Config.ARGB_8888)
    private val w = output.width
    private val h = output.height

    private fun line(y: Float, kind: StrokeKind = StrokeKind.PEN, color: Int = Color.BLUE) =
        Stroke(kind,color,if (kind == StrokeKind.HIGHLIGHTER) 42f else 8f,
            floatArrayOf(-1450f,y,.8f,1450f,y,.8f))

    private fun draw(x: Float = 322f, y: Float = 88f, scale: Float = .5f,
                     exclude: Set<PageItem>? = null, moving: Boolean = false) {
        output.eraseColor(Color.TRANSPARENT)
        val c = Canvas(output)
        assertTrue(tiles.draw(c,page,null,exclude,page.bgColor,w,h,x,y,scale,moving))
        assertEquals(1,c.saveCount)
    }

    @Test fun gridDotsAndHighlightsMatchDirectDrawingAcrossNegativeAndPositiveTiles() {
        page.items.add(line(0f))
        page.items.add(line(0f,StrokeKind.HIGHLIGHTER,0x99ffff00.toInt()))
        val curve = Stroke(StrokeKind.PEN,Color.RED,1f,
            floatArrayOf(-480f,-100f,.4f,0f,0f,.9f,1250f,1040f,.7f))
        val reference = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        val expected = IntArray(w*h)
        val actual = IntArray(w*h)
        fun compare(withCurve: Boolean) {
            for (paper in listOf(0xfffff9e6.toInt(),0xff192331.toInt())) {
                page.bgColor = paper
                for (template in listOf(Template.GRID,Template.DOTTED,Template.LINED)) {
                    page.template = template
                    page.touch()
                    draw()
                    val c = Canvas(reference)
                    c.translate(322f,88f)
                    c.scale(.5f,.5f)
                    val vis = RectF(-668f,-200f,(w-322f)*2+24,(h-88f)*2+24)
                    PageRenderer.drawInfiniteRegion(c,page,vis,null,minInkWidth=PageRenderer.minimumScreenWidth(.5f))
                    reference.getPixels(expected,0,w,0,0,w,h)
                    output.getPixels(actual,0,w,0,0,w,h)
                    var different = 0
                    var peak = 0
                    for (i in actual.indices) {
                        val a = actual[i]
                        val b = expected[i]
                        if (a == b) continue
                        val delta = maxOf(abs(Color.red(a)-Color.red(b)),abs(Color.green(a)-Color.green(b)),
                            abs(Color.blue(a)-Color.blue(b)))
                        if (delta > 8) different++
                        peak = maxOf(peak,delta)
                    }
                    val maxChannelError = if (withCurve) 50 else 2
                    assertTrue("$template curve=$withCurve: $different pixels, max delta $peak",
                        different < w*h/1000 && peak <= maxChannelError)
                }
            }
        }
        compare(false)
        page.items.add(curve)
        compare(true)
    }

    @Test fun panningAndPinchingLeaveNoSeamsAndBoundRetainedTiles() {
        val data = IntArray(w*h)
        for (i in -8..8) {
            draw(i*712.25f+17.4f,i*426.75f+.6f,if (i%2==0) .5f else .44f,moving=true)
            output.getPixels(data,0,w,0,0,w,h)
            assertTrue("seam on frame $i",data.all { it == Color.WHITE })
            assertTrue(tiles.size <= 24)
        }
        tiles.clear()
        assertEquals(0,tiles.size)
    }

    @Test fun strokesExclusionErasureAndUndoDoNotLeaveGhosts() {
        val base = line(0f)
        page.items.add(base)
        draw()
        assertEquals(Color.BLUE,output.getPixel(322,88))
        draw(exclude=setOf(base))
        assertEquals(Color.WHITE,output.getPixel(322,88))
        val red = line(100f,color=Color.RED)
        page.items.add(red)
        val before = page.version
        page.touchStroke(1)
        tiles.strokeChanged(page,before,1)
        draw()
        for (x in listOf(50,322,834)) {
            assertEquals(Color.BLUE,output.getPixel(x,88))
            assertEquals(Color.RED,output.getPixel(x,138))
        }
        val eraseVersion = page.version
        page.items.removeAt(0)
        page.touch()
        tiles.erased(page,eraseVersion,2,base.bounds)
        draw()
        assertEquals(Color.WHITE,output.getPixel(322,88))
        assertEquals(Color.RED,output.getPixel(322,138))
        val undoVersion = page.version
        page.items.clear()
        page.touchStroke(0)
        tiles.strokeChanged(page,undoVersion,0)
        draw()
        assertEquals(Color.WHITE,output.getPixel(322,138))
    }

    @Test fun movingAcrossTilesAndUndoRestoreBothEnds() {
        val start = Stroke(StrokeKind.PEN,Color.RED,12f,floatArrayOf(-450f,10f,1f,-370f,10f,1f))
        val end = Stroke(StrokeKind.PEN,Color.BLUE,12f,floatArrayOf(1150f,10f,1f,1230f,10f,1f))
        val change = Change.Replace(page,intArrayOf(0),listOf(start),listOf(end))
        page.items.add(start)
        draw()
        assertEquals(Color.RED,output.getPixel(120,93))
        for (item in listOf(end,start)) {
            val version = page.version
            page.replaceAt(change.positions,listOf(item))
            tiles.replaced(change,version)
            draw()
            assertEquals(if (item === end) Color.WHITE else Color.RED,output.getPixel(120,93))
            assertEquals(if (item === end) Color.BLUE else Color.WHITE,output.getPixel(920,93))
        }
    }

    @Test fun decodedExcerptRefreshesBothSidesOfSeamAndRetiredTilesStaySilent() {
        val file = App.instance.cacheDir.resolve("overview-test.png")
        val source = Bitmap.createBitmap(160,80,Bitmap.Config.ARGB_8888)
        source.eraseColor(Color.MAGENTA)
        file.outputStream().use { Exporter.writePng(source,it) }
        source.recycle()
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        var refreshes = 0
        val cache = OverviewTiles { refreshes++ }
        page.items.add(ImageItem(file.name,RectF(-80f,20f,80f,100f)))
        fun drawImage() {
            assertTrue(cache.draw(Canvas(output),page,file.parentFile,null,Color.WHITE,w,h,322f,88f,.5f,false))
        }
        fun waitForImage() {
            for (i in 0..200) {
                main.idle()
                if (ImageCache.getOrRequest(file,80f,{}) != null) return
                Thread.sleep(10)
            }
            fail("missing thumbnail")
        }
        try {
            ImageCache.clear()
            drawImage()
            waitForImage()
            assertEquals(2,refreshes)
            drawImage()
            for (x in 319..325) assertEquals(Color.MAGENTA,output.getPixel(x,110))
            cache.clear()
            ImageCache.clear()
            drawImage()
            cache.clear()
            waitForImage()
            assertEquals(2,refreshes)
        } finally {
            cache.clear()
            ImageCache.clear()
            file.delete()
        }
    }

    @Test fun fitAndExportUseWrappedTextAndIgnoreHiddenContent() {
        val text = TextItem("many words ".repeat(20),-30f,-60f,135f,22f,Color.BLACK)
        val hidden = line(100_000f).also { it.layer = "private" }
        page.items.addAll(listOf(text,hidden))
        page.layerState = """{"layers":{"private":{"hidden":true}}}"""
        val estimate = text.measuredHeight
        val export = Exporter.infiniteContentBounds(page)
        assertTrue(text.measuredHeight > estimate*5)
        assertEquals(text.bounds.bottom+44,export.bottom,.01f)
        val view = InkCanvasView(App.instance).apply {
            layout(0,0,w,h)
            setDocument(Notebook("fit","fit",arrayListOf(page)),context.cacheDir,null)
        }
        val frame = view.selectionScreenRect(InkCanvasView.Selection(0,listOf(text)))
        assertEquals(h/2f,frame.centerY(),.1f)
        assertTrue(frame.top >= 0 && frame.bottom <= h)
        page.items.remove(text)
        page.touch()
        view.fitInfiniteContent()
        assertEquals(1f,view.zoomRatio(),.001f)
        assertEquals(RectF(0f,0f,page.width,page.height),Exporter.infiniteContentBounds(page))
    }
}
