package com.inknote.app.ink

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.platform.app.InstrumentationRegistry
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.Template
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.roundToInt

class DenseCanvasRenderTest {
    @Test fun cachedPaperSurvivesHardwarePanWriteAndUndo() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        val page = Page(width=900f,height=1400f,template=Template.BLANK)
        repeat(1200) {
            val x = 10f + it%60 * 14f
            val y = 20f + it/60 * 11f
            page.items.add(Stroke(StrokeKind.PEN, Color.BLACK, 2f, floatArrayOf(x,y,.4f,x+6f,y+4f,.8f)))
        }
        val blue = Stroke(StrokeKind.BALLPOINT, Color.BLUE, 14f, floatArrayOf(20f,450f,1f,880f,450f,1f))
        page.items.add(blue)
        val anchor = InkCanvasView.Selection(0,listOf(blue))
        val root = RenderNode("dense paper test").apply { setPosition(0,0,960,780) }
        val output = ImageReader.newInstance(960,780,PixelFormat.RGBA_8888,3,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
        val renderer = HardwareRenderer()
        lateinit var view: InkCanvasView
        fun draw(): Bitmap {
            val c = root.beginRecording()
            try { view.draw(c) } finally { root.endRecording() }
            renderer.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val end = SystemClock.uptimeMillis()+2000
            var image = output.acquireLatestImage()
            while (image == null && SystemClock.uptimeMillis() < end) {
                SystemClock.sleep(10)
                image = output.acquireLatestImage()
            }
            return checkNotNull(image).use { frame ->
                checkNotNull(frame.hardwareBuffer).use { buffer ->
                    val hw = checkNotNull(Bitmap.wrapHardwareBuffer(buffer,null))
                    try { checkNotNull(hw.copy(Bitmap.Config.ARGB_8888,false)) } finally { hw.recycle() }
                }
            }
        }
        var down = SystemClock.uptimeMillis()
        fun event(action: Int, x: Float, y: Float) {
            val time = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) down = time
            val e = MotionEvent.obtain(down,time,action,x,y,0)
            try { check(view.dispatchTouchEvent(e)) } finally { e.recycle() }
        }
        fun verify(color: Int) {
            val bitmap = draw()
            val y = view.selectionScreenRect(anchor).centerY().roundToInt()
            try {
                for (x in 310..650) assertEquals("x=$x, y=$y",Color.BLUE,bitmap.getPixel(x,y))
                assertEquals(color,bitmap.getPixel(480,520))
            } finally { bitmap.recycle() }
        }
        try {
            renderer.setSurface(output.surface)
            renderer.setContentRoot(root)
            runner.runOnMainSync {
                view = InkCanvasView(context).apply {
                    layout(0,0,960,780)
                    stylusOnlyOverride = false
                    setDocument(Notebook("test","test",arrayListOf(page)),context.cacheDir,null)
                    tool = Tool.HAND
                }
                verify(Color.WHITE)
                val before = view.selectionScreenRect(anchor).centerY()
                event(MotionEvent.ACTION_DOWN,480f,500f)
                event(MotionEvent.ACTION_MOVE,480f,380f)
                assertEquals(before-120f,view.selectionScreenRect(anchor).centerY(),.1f)
                verify(Color.WHITE)
                event(MotionEvent.ACTION_CANCEL,480f,380f)
                view.tool = Tool.BALLPOINT
                view.strokeWidth[StrokeKind.BALLPOINT.ordinal] = 10f
                view.strokeColor[StrokeKind.BALLPOINT.ordinal] = Color.RED
                event(MotionEvent.ACTION_DOWN,300f,520f)
                event(MotionEvent.ACTION_MOVE,480f,520f)
                event(MotionEvent.ACTION_UP,650f,520f)
                verify(Color.RED)
                view.undoAction()
                verify(Color.WHITE)
                view.redoAction()
                verify(Color.RED)
            }
        } finally {
            renderer.destroy()
            output.close()
        }
    }
}
