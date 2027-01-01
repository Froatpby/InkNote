package com.inknote.app.ui

import android.content.Context
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import com.inknote.app.model.FunctionPlot
import com.inknote.app.model.PlotSpec
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

internal fun PlotSpec.navigate(startX: Double, startY: Double, x: Double, y: Double, zoom: Double): PlotSpec {
    val w = xmax-xmin
    val h = ymax-ymin
    val minimum = max(w,h)/200000.0
    val factor = zoom.coerceIn(minimum,max(minimum,min(w,h)/.001001))
    val newWidth = (w/factor).coerceIn(.001001,200000.0)
    val newHeight = (h/factor).coerceIn(.001001,200000.0)
    val left = (xmin + w*startX - newWidth*x).coerceIn(-100000.0,100000.0-newWidth)
    val bottom = (ymin + h*startY - newHeight*y).coerceIn(-100000.0,100000.0-newHeight)
    return copy(xmin=left,xmax=min(100000.0,left+newWidth),ymin=bottom,ymax=min(100000.0,bottom+newHeight))
}

internal class PlotBoard(ctx: Context, initial: PlotSpec) : View(ctx) {
    constructor(ctx: Context) : this(ctx,PlotSpec())
    var onProbe: (Double) -> Unit = {}
    var onRange: (PlotSpec) -> Unit = {}
    var chart = FunctionPlot(initial)
    var probe: Double? = null
    var hits = emptyList<Pair<Double,Double>>()
    private var preview: PlotSpec? = null
    private var start: PlotSpec? = null
    private var startX = 0.0
    private var startY = 0.0
    private var span = 0.0
    private var navigating = false
    private val minSpan = 8.0 * resources.displayMetrics.density

    init {
        contentDescription = "函数图像，单指查看坐标，双指缩放和平移"
        isClickable = true
    }

    override fun onDraw(c: Canvas) = StudyFigures.drawPlot(c,chart,width,height,probe,hits,preview ?: chart.spec)

    fun zoom(factor: Double) {
        if (isEnabled) onRange(chart.spec.navigate(.5,.5,.5,.5,factor))
    }

    override fun performClick(): Boolean {
        super.performClick()
        if (probe == null) onProbe((chart.spec.xmin+chart.spec.xmax)/2)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width < 10 || height < 10) return false
        val box = StudyFigures.plotBox(chart,width,height)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                start = null
                preview = null
                navigating = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                navigating = true
                probe = null
                start = null
            }
            MotionEvent.ACTION_POINTER_UP -> {
                start = null
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val range = preview
                preview = null
                start = null
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    if (range != null) onRange(range) else if (!navigating) performClick()
                }
                navigating = false
                invalidate()
                return true
            }
        }
        if (event.pointerCount >= 2) {
            val x = ((event.getX(0)+event.getX(1))*.5-box.left)/box.width()
            val y = (box.bottom-(event.getY(0)+event.getY(1))*.5)/box.height()
            val distance = hypot(event.getX(0)-event.getX(1),event.getY(0)-event.getY(1)).toDouble()
            val original = start
            if (original == null) {
                if (distance < minSpan) return true
                start = preview ?: chart.spec
                span = distance
                startX = x
                startY = y
            } else {
                preview = original.navigate(startX,startY,x,y,max(distance,minSpan)/span)
            }
            postInvalidateOnAnimation()
        } else if (!navigating) {
            val fraction = ((event.x-box.left)/box.width()).coerceIn(0f,1f)
            val bounds = chart.spec
            onProbe(bounds.xmin + fraction*(bounds.xmax-bounds.xmin))
        }
        return true
    }
}
