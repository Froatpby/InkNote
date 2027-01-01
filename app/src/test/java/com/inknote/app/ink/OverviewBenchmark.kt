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
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverviewBenchmark {
    @Test fun panAndReturn() = exercise(60_000, false)

    @Test fun softwareRasterization() = exercise(12_000, true)

    private fun exercise(strokeCount: Int, software: Boolean) {
        assumeTrue(System.getenv("INKNOTE_BENCH") == "1")
        val page = Page(isInfinite = true, template = Template.DOTTED)
        repeat(strokeCount) { i ->
            val x = (i%500 - 250)*22f
            val y = (i/500 - strokeCount/1000) * (if (software) 130f else 26f)
            val pts = floatArrayOf(x,y,.4f,x+5,y+12,.9f,x+10,y+5,.6f,x+15,y+13,.3f)
            page.items.add(Stroke(StrokeKind.PEN,Color.BLACK,2f,pts))
        }
        val view = InkCanvasView(App.instance).apply {
            layout(0,0,1280,800)
            stylusOnlyOverride = true
            tool = Tool.HAND
            setDocument(Notebook("board","board",arrayListOf(page)),context.cacheDir,null)
        }
        check(kotlin.math.abs(view.zoomRatio()-.18f) < .001f)
        val anchor = InkCanvasView.Selection(0,listOf(page.items[strokeCount/2]))
        val start = view.selectionScreenRect(anchor).centerX()
        val bitmap = if (software) Bitmap.createBitmap(1280,800,Bitmap.Config.ARGB_8888) else null
        val raster = bitmap?.let { Canvas(it) }
        val test = if (software) "raster12k" else "record60k"
        val output = RenderNode("test window").apply { setPosition(0,0,1280,800) }
        var clock = 5000L
        fun frame(action: Int, x: Float) {
            clock += 16L
            val e = MotionEvent.obtain(5000L,clock,action,x,400f,0)
            try { check(view.dispatchTouchEvent(e)) } finally { e.recycle() }
            if (raster != null) view.draw(raster) else {
                val c = output.beginRecording()
                check(c.isHardwareAccelerated)
                try { view.draw(c) } finally { output.endRecording() }
            }
        }
        val cold = measureNanoTime { frame(MotionEvent.ACTION_DOWN,120f) }
        fun run(label: String, frames: Int) {
            val times = LongArray(frames) { n ->
                val step = 26 - kotlin.math.abs((n+1)%52-26)
                val duration = measureNanoTime { frame(MotionEvent.ACTION_MOVE,120f+step*40f) }
                check(kotlin.math.abs(view.selectionScreenRect(anchor).centerX() - start - step*40f) < .01f)
                duration
            }
            times.sort()
            println("OVERVIEW $test $label frames=$frames meanUs=${times.average().toLong()/1000} " +
                "p50Us=${times[frames/2]/1000} p95Us=${times[(frames*95-1)/100]/1000} " +
                "maxUs=${times.last()/1000} over16ms=${times.count { it>16_666_667L }}")
        }
        println("OVERVIEW $test coldUs=${cold/1000}")
        run("first",52)
        run("repeat",156)
        frame(MotionEvent.ACTION_CANCEL,120f)
        output.discardDisplayList()
        bitmap?.recycle()
        check(page.items.size==strokeCount)
    }
}
