package com.inknote.app.ui

import android.content.Intent
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.inknote.app.model.PlotSpec
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlotGestureTest {
    private fun children(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { children(v.getChildAt(it)) } else emptyList()

    @Test fun functionKeysPairWrapAndSkipClosingParentheses() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val host = runner.startActivitySync(Intent(runner.targetContext,LibraryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var editor: FigureDialog
        try {
            runner.runOnMainSync {
                editor = FigureDialog(host,"plot",null) {}
                editor.show()
            }
            runner.waitForIdleSync()
            runner.runOnMainSync {
                val views = children(editor.window!!.decorView).filterIsInstance<TextView>()
                val expr = views.filterIsInstance<EditText>().single { it.contentDescription == "函数表达式" }
                fun press(label: String) {
                    val key = views.single { it !is EditText && it.text == label }
                    assertTrue(label,key.paint.measureText(label) <= key.width-key.compoundPaddingLeft-key.compoundPaddingRight)
                    assertTrue(key.performClick())
                }
                for (name in listOf("sin","cos","tan","ln","log","sqrt","abs","e^","")) {
                    expr.setText("")
                    press(if (name.isEmpty()) "(" else "$name()")
                    assertEquals("$name()",expr.text.toString())
                    assertEquals(name.length+1,expr.selectionStart)
                    press("x")
                    press(")")
                    assertEquals("$name(x)",expr.text.toString())
                    assertEquals(expr.length(),expr.selectionStart)
                    assertTrue(views.single { it.text == "插入" }.isEnabled)
                }
                expr.setText("2+x+1")
                expr.setSelection(5,2)
                press("sin()")
                assertEquals("2+sin(x+1)",expr.text.toString())
                assertEquals(expr.length(),expr.selectionStart)
                expr.setText("x\nx^2")
                expr.selectAll()
                press("cos()")
                assertEquals("cos(x)\ncos(x^2)",expr.text.toString())
                expr.setText("sin(")
                expr.setSelection(4)
                press("cos()")
                press("x")
                press(")")
                press(")")
                press("^2")
                assertEquals("sin(cos(x))^2",expr.text.toString())
                assertTrue(views.single { it.text == "插入" }.isEnabled)
            }
        } finally {
            runner.runOnMainSync {
                editor.dismiss()
                host.finish()
            }
        }
    }

    @Test fun pinchPanSaveAndReopenPreservesWindowAndCalculation() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val host = runner.startActivitySync(Intent(runner.targetContext,LibraryActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        lateinit var editor: FigureDialog
        lateinit var saved: JSONObject
        val original = PlotSpec(listOf("x^2+1"),tangent=5.0,from=-4.0,to=4.0)
        try {
            runner.runOnMainSync {
                editor = FigureDialog(host,"plot",original.json()) { saved = it }
                editor.show()
            }
            runner.waitForIdleSync()
            runner.runOnMainSync {
                val views = children(editor.window!!.decorView)
                val plot = views.filterIsInstance<PlotBoard>().single()
                val start = SystemClock.uptimeMillis()
                fun event(action: Int, vararg xs: Float) {
                    val props = Array(xs.size) { MotionEvent.PointerProperties().apply {
                        id = it
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    } }
                    val coords = Array(xs.size) { MotionEvent.PointerCoords().apply {
                        x = plot.width*xs[it]
                        y = plot.height*.4f
                        pressure = 1f
                    } }
                    val e = MotionEvent.obtain(start,SystemClock.uptimeMillis(),action,xs.size,props,coords,
                        0,0,1f,1f,0,0,InputDevice.SOURCE_TOUCHSCREEN,0)
                    try { assertTrue(plot.dispatchTouchEvent(e)) } finally { e.recycle() }
                }
                event(MotionEvent.ACTION_DOWN,.4f)
                event(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),.4f,.6f)
                event(MotionEvent.ACTION_MOVE,.35f,.75f)
                event(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),.35f,.75f)
                event(MotionEvent.ACTION_UP,.35f)
                val spec = plot.chart.spec
                assertEquals(6.0,spec.xmax-spec.xmin,1e-4)
                assertEquals(4.0,spec.ymax-spec.ymin,1e-4)
                assertTrue(spec.xmin < -3.0)
                assertEquals(original.tangent,spec.tangent)
                val x = views.filterIsInstance<EditText>().single { it.contentDescription == "x 最小值" }
                assertEquals(spec.xmin,x.text.toString().toDouble(),1e-6)
                views.filterIsInstance<TextView>().single { it.text == "保存" }.performClick()
                editor = FigureDialog(host,"plot",saved) {}
                editor.show()
                val reopened = children(editor.window!!.decorView).filterIsInstance<PlotBoard>().single()
                assertEquals(spec,reopened.chart.spec)
            }
        } finally {
            runner.runOnMainSync {
                editor.dismiss()
                host.finish()
            }
        }
    }
}
