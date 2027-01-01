package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RenderNode
import android.view.MotionEvent
import com.inknote.app.App
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.Template
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DenseInkBenchmark {
    @Test fun paperRaster() = exercise(false, false)
    @Test fun boardRaster() = exercise(true, false)
    @Test fun paperRecording() = exercise(false, true)
    @Test fun boardRecording() = exercise(true, true)

    private fun exercise(board: Boolean, recording: Boolean) {
        assumeTrue(System.getenv("INKNOTE_BENCH") == "1")
        val page = Page(isInfinite = board, template = Template.GRID)
        repeat(12_000) {
            val x = 20f + it % 100 * 5.5f
            val y = 36f + it / 100 * 6.4f
            page.items.add(Stroke(StrokeKind.PEN, Color.BLACK, 1.2f,
                floatArrayOf(x,y,.3f,x+1f,y+3,.8f,x+3,y+1,.6f,x+4,y+4,.4f)))
        }
        val view = InkCanvasView(App.instance).apply {
            layout(0,0,899,720)
            tool = Tool.HAND
            stylusOnlyOverride = false
            setDocument(Notebook("dense","dense",arrayListOf(page)),context.cacheDir,null)
            restorePosition(InkCanvasView.ViewPosition(page.id,295f,420f,1.5f))
            layout(0,0,900,720)
        }
        val output = RenderNode("test").apply { setPosition(0,0,900,720) }
        val bitmap = Bitmap.createBitmap(900,720,Bitmap.Config.ARGB_8888)
        val pixels = Canvas(bitmap)
        fun draw() {
            if (!recording) view.draw(pixels) else {
                val c = output.beginRecording()
                try { view.draw(c) } finally { output.endRecording() }
            }
        }
        var clock = 1000L
        var down = clock
        fun event(action: Int, x: Float, y: Float) {
            clock += 16L
            if (action == MotionEvent.ACTION_DOWN) down = clock
            val e = MotionEvent.obtain(down,clock,action,x,y,0)
            try { check(view.dispatchTouchEvent(e)) } finally { e.recycle() }
        }
        fun measure(name: String, count: Int, frame: (Int) -> Unit) {
            val times = LongArray(count) { i -> measureNanoTime { frame(i) } }.sorted()
            val target = if (recording) "record" else "raster"
            val mode = if (board) "board" else "paper"
            println("DENSE $mode $target $name n=$count p50us=${times[count/2]/1000} " +
                "p95us=${times[(count*95-1)/100]/1000} maxus=${times.last()/1000} meanus=${times.average().toLong()/1000}")
        }
        draw()
        val start = view.viewPosition()!!
        check(abs(start.zoom-1.5f)<.001f)
        event(MotionEvent.ACTION_DOWN,450f,500f)
        fun pan(i: Int) {
            val delta = (16-abs(16-(i+1)%32))*18f
            event(MotionEvent.ACTION_MOVE,450f,500f-delta)
            draw()
            check(abs((view.viewPosition()!!.y-start.y)*view.scale-delta)<.2f)
        }
        repeat(32,::pan)
        measure("pan",64,::pan)
        event(MotionEvent.ACTION_CANCEL,450f,500f)
        view.tool = Tool.BALLPOINT
        measure("write",96) {
            val x = 180f + it%16 * 8f
            val y = 270f + it/16 * 8f
            event(MotionEvent.ACTION_DOWN,x,y)
            event(MotionEvent.ACTION_MOVE,x+2,y+4)
            view.drawOverlay(pixels)
            event(MotionEvent.ACTION_UP,x+6,y+5)
            draw()
        }
        check(page.items.size == 12_096)
        measure("undo",48) {
            view.undoAction()
            draw()
        }
        check(page.items.size == 12_048)
        view.tool = Tool.ERASER
        view.eraserSizeDp = 8f
        event(MotionEvent.ACTION_DOWN,200f,360f)
        measure("erase",48) {
            event(MotionEvent.ACTION_MOVE,200f+(it+1)*10,360f)
            draw()
        }
        event(MotionEvent.ACTION_UP,680f,360f)
        view.undoAction()
        check(page.items.size == 12_048)
        output.discardDisplayList()
        bitmap.recycle()
    }
}
