package com.inknote.app

import android.view.MotionEvent
import com.inknote.app.model.*
import com.inknote.app.ui.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34], application=App::class, qualifiers="w1280dp-h800dp-land-mdpi")
class PlotInputTest {
    private fun ink(vararg lines: String) = lines.map { line ->
        line.split(" ").map { it.toFloat() }.toFloatArray()
    }
    private fun read(expected: String,vararg lines: String) {
        val result = FormulaInk.candidates(ink(*lines))
        assertEquals(result.toString(),expected,result.firstOrNull())
    }
    @Test fun polynomialIncludesHandwrittenPowerAndPrefix() {
        read("x^2+1","2 33 14 60 24 66 38 33","39 33 12 92",
            "50 42 81 45","52 59 82 60","101 37 139 78","137 33 109 66 96 75",
            "141 15 145 9 154 6 162 9 165 16 158 24 144 35 167 34",
            "183 55 225 57","204 36 201 76","252 37 247 75")
        read("2x-3","1 22 7 14 15 11 26 16 25 27 1 51 31 50","41 14 70 50","73 15 42 50",
            "84 31 118 30","135 12 154 11 160 18 154 26 145 30 156 31 162 40 159 48 146 52 134 48")
    }
    @Test fun commonFunctionsFractionsAndRoots() {
        read("sin(x)","19 21 12 18 4 20 1 23 5 29 16 34 19 39 15 43 5 45 1 42",
            "30 21 29 44","30 13 31 14","40 18 40 43 42 27 50 20 57 24 60 44",
            "75 10 67 21 66 37 72 52","83 20 104 46","104 18 83 44","116 10 122 23 122 36 116 51")
        read("((1)/(x))","17 2 15 25","2 31 38 32","7 39 29 65","28 39 8 65")
        read("sqrt(x)","0 22 7 22 14 47 23 0 72 1","35 11 60 38","56 14 32 40")
    }

    @Test fun pinchAnchorsPlotWithIntegralAndChangesBothAxes() {
        val spec = PlotSpec(listOf("x^2"),tangent=5.0,from=-5.0,to=4.0)
        val next = spec.navigate(.25,.5,.5,.75,2.0)
        assertEquals(-6.0,next.xmin,1e-6)
        assertEquals(0.0,next.xmax,1e-6)
        assertEquals(-3.0,next.ymin,1e-6)
        assertEquals(1.0,next.ymax,1e-6)
        assertEquals(FunctionPlot(spec).area!!,FunctionPlot(next).area!!,1e-6)
        val extreme = next.navigate(.3,.7,8.0,5.0,1e12).navigate(.9,.6,.6,.3,1e-12)
        assertTrue(extreme.xmin >= -100000 && extreme.xmax <= 100000)
    }

    @Test fun twoFingerGestureCommitsOnceWithoutSpuriousReadout() {
        val board = PlotBoard(App.instance,PlotSpec())
        board.layout(0,0,660,440)
        var commits = 0
        var result: PlotSpec? = null
        var probes = 0
        board.onProbe = { probes++ }
        board.onRange = { result = it; commits++ }
        fun touch(action: Int, vararg xs: Float) {
            val p = Array(xs.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val c = Array(xs.size) { MotionEvent.PointerCoords().apply { x = xs[it]; y = 180f; pressure = 1f } }
            val event = MotionEvent.obtain(0,10,action,xs.size,p,c,0,0,1f,1f,0,0,0,0)
            board.onTouchEvent(event)
            event.recycle()
        }
        touch(0,240f)
        touch(261,240f,440f)
        touch(2,130f,530f)
        touch(262,130f,530f)
        touch(2,145f)
        touch(1,145f)
        assertEquals(1,commits)
        assertEquals(1,probes)
        assertEquals(6.0,result!!.xmax-result!!.xmin,1e-6)
        touch(0,200f)
        touch(261,200f,400f)
        touch(2,225f,425f)
        touch(3,225f,425f)
        assertEquals(1,commits)
    }
}
