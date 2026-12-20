package com.inknote.app.ink

import android.graphics.*
import android.view.MotionEvent
import com.inknote.app.App
import com.inknote.app.data.Exporter
import com.inknote.app.data.NotebookSerializer
import com.inknote.app.model.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.system.measureNanoTime

/** Local comparison only. Timing is deliberately not a unit-test assertion. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CanvasBenchmark {
    @Test fun movingSelectionOnLargeBoard() {
        org.junit.Assume.assumeTrue(System.getenv("INKNOTE_BENCH") == "1")
        val page = Page(isInfinite = true, template = Template.BLANK)
        repeat(40_000) {
            val x = (it%200 - 100)*300f
            val y = (it/200 - 100)*300f
            page.items.add(Stroke(StrokeKind.PEN, Color.BLACK, 2f, floatArrayOf(x,y,1f,x+20,y,1f)))
        }
        val view = InkCanvasView(App.instance).apply {
            layout(0,0,1000,1000)
            setDocument(Notebook("drag","drag",arrayListOf(page)),context.cacheDir,null)
        }
        val area = RectF(-500f,-500f,500f,500f)
        val original = ImageItem("crop_clip.png",RectF(-170f,-100f,170f,100f))
        page.items.add(original)
        page.touch()
        check(original in page.candidates(area))
        fun bench(label: String, count: Int, block: () -> Unit) {
            repeat(3) { repeat(count) { block() } }
            val samples = List(11) { measureNanoTime { repeat(count) { block() } } / count }.sorted()
            println("BENCH $label median ${samples[5]} ns/op range ${samples.first()}..${samples.last()}")
        }
        var distance = 0f
        bench("move-and-query-40k", 1) {
            distance = 360f-distance
            val img = ImageItem(original.fileName, RectF(original.rect).apply { offset(distance,0f) })
            check(view.replaceItem(0,page.items.last(),img))
            check(img in page.candidates(area))
        }
        val strokes = List(2000) {
            val x = it%50*6f
            val y = it/50*5f
            Stroke(StrokeKind.PEN, Color.BLUE, 1f, floatArrayOf(x,y,1f,x+3,y+2,1f))
        }
        InkCanvasView.clipboard = strokes
        try { check(view.paste(0,0f,0f)) } finally { InkCanvasView.clearClipboard() }
        val r = view.selectionScreenRect(view.selection!!)
        val target = RenderNode("drag benchmark")
        target.setPosition(0,0,1000,1000)
        var time = 1000L
        fun event(what: Int, offset: Float) {
            time += 16
            val e = MotionEvent.obtain(1000,time,what,r.centerX()+offset,r.centerY(),0)
            try { check(view.onTouchEvent(e)) } finally { e.recycle() }
        }
        event(MotionEvent.ACTION_DOWN,0f)
        var dx = 0f
        bench("drag-2k", 8) {
            dx = (dx+4f)%140f
            event(MotionEvent.ACTION_MOVE,dx)
            val c = target.beginRecording()
            try { view.drawOverlay(c) } finally { target.endRecording() }
        }
        event(MotionEvent.ACTION_UP,dx)
        check(kotlin.math.abs(view.selectionScreenRect(view.selection!!).centerX()-r.centerX()-dx)<.1f)
        target.discardDisplayList()
    }

    @Test fun excerptViewport() {
        org.junit.Assume.assumeTrue(System.getenv("INKNOTE_BENCH") == "1")
        val page = Page(isInfinite=true)
        repeat(12000) { i ->
            val x = (i%120 - 60)*480f
            val y = (i/120 - 50)*360f
            page.items.add(ImageItem("clip$i.png",RectF(x,y,x+340,y+235)))
        }
        val viewport = RectF()
        fun pan() {
            repeat(100) {
                val x = (it-50)*480f
                viewport.set(x,0f,x+850f,630f)
                check(page.candidates(viewport).count { RectF.intersects(viewport,it.bounds) } == 4)
            }
        }
        repeat(2) { pan() }
        val ns = List(7) { measureNanoTime { pan() } / 100 }.sorted()
        println("BENCH excerpt-query median ${ns[3]} ns/op range ${ns.first()}..${ns.last()}")
    }

    @Test fun attachmentRoundTrip() {
        org.junit.Assume.assumeTrue(System.getenv("INKNOTE_BENCH") == "1")
        fun pane(name: String) = InkCanvasView(App.instance).apply {
            layout(0,0,800,800)
            val dir = App.instance.cacheDir.resolve(name).apply { mkdirs() }
            setDocument(Notebook(name,name,arrayListOf(Page(width=800f,height=800f))),dir,null)
        }
        val a = pane("benchLeft")
        val b = pane("benchRight")
        val asset = a.dir!!.resolve("crop_bench.png")
        val pixels = Bitmap.createBitmap(1600,900,Bitmap.Config.ARGB_8888)
        val random = java.util.Random(1)
        val row = IntArray(pixels.width)
        repeat(pixels.height) { y ->
            for (i in row.indices) row[i] = random.nextInt() or Color.BLACK
            pixels.setPixels(row,0,row.size,0,y,row.size,1)
        }
        asset.outputStream().use { Exporter.writePng(pixels,it) }
        pixels.recycle()
        check(a.insertImage(asset.name,1600,900))
        val point = PointF(400f,400f)
        fun roundTrip() {
            check(a.moveSelectionTo(b,a.selection!!,point) {})
            check(b.moveSelectionTo(a,b.selection!!,point) {})
        }
        repeat(2) { roundTrip() }
        val ns = List(7) { measureNanoTime { roundTrip() } }.sorted()
        println("BENCH attachment-roundtrip bytes=${asset.length()} median ${ns[3]} ns/op range ${ns.first()}..${ns.last()}")
        check(a.notebook!!.pages.single().items.size == 1 && b.notebook!!.pages.single().items.isEmpty())
    }

    @Test fun sparseCanvas() {
        org.junit.Assume.assumeTrue(System.getenv("INKNOTE_BENCH") == "1")
        fun bench(label: String, count: Int, block: (Int) -> Unit) {
            repeat(2) { repeat(count, block) }
            val times = List(7) { measureNanoTime { repeat(count, block) } / count }.sorted()
            println("BENCH $label median ${times[3]} ns/op, range ${times.first()}..${times.last()}")
        }
        val page = Page(isInfinite = true, template = Template.BLANK)
        repeat(40_000) { i ->
            val x = (i % 200 - 100) * 320f + 15f
            val y = (i / 200 - 100) * 320f + 15f
            page.items.add(Stroke(StrokeKind.PEN, Color.BLACK, 2f, floatArrayOf(x,y,1f,x+25,y+10,1f)))
        }
        val target = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val c = Canvas(target)
        val rect = RectF()
        bench("pan-items", 100) {
            val x = (it - 50) * 320f
            rect.set(x, 0f, x+640, 480f)
            c.save()
            c.translate(-x, 0f)
            PageRenderer.drawInfiniteItems(c, page, rect, null, null)
            c.restore()
        }
        check(target.getPixel(15,15) != 0)
        target.recycle()
        val book = Notebook("bench", "bench", arrayListOf(page))
        val bytes = NotebookSerializer.write(book)
        bench("load", 1) {
            check(NotebookSerializer.read("bench", bytes.inputStream()).pages.single().items.size == 40_000)
        }
        val file = App.instance.cacheDir.resolve("benchmark.png")
        val normal = page.snapshotCopy().apply { isInfinite = false }
        bench("page-crop", 1) {
            check(Exporter.renderCroppedRegionToFile(normal, RectF(0f,0f,180f,120f),null,null,file) != null)
        }
        file.delete()
        val view = InkCanvasView(App.instance)
        view.setDocument(book, App.instance.cacheDir, null)
        InkCanvasView.clipboard = page.items.take(8000)
        check(view.paste(0, 200f, 200f))
        InkCanvasView.clearClipboard()
        bench("recolor-8k", 1) { view.recolorSelection(Color.BLUE + it) }
    }
}
