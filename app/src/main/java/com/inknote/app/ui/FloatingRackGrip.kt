package com.inknote.app.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.view.doOnLayout
import com.inknote.app.Prefs
import com.inknote.app.R
import kotlin.math.abs

internal enum class RackEdge { FREE, TOP, BOTTOM, LEFT, RIGHT }

@SuppressLint("ViewConstructor")
internal class FloatingRackGrip(private val rack: PenRack, private val moved: () -> Unit) : View(rack.context) {
    private fun dp(n: Int) = UiKit.dp(context, n.toFloat()).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val gap = dp(8)
    private val snap = dp(44)
    private val release = dp(64)
    private var savedEdge = Prefs.getString("floatingRackEdge", "TOP").let { saved ->
        RackEdge.entries.firstOrNull { it.name == saved } ?: RackEdge.TOP
    }
    private var fractionX = Prefs.getFloat("floatingRackX", .5f)
    private var fractionY = Prefs.getFloat("floatingRackY", 0f)
    private var pointer = -1
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startY = 0f
    private var startWidth = 0
    private var grabX = 0f
    private var grabY = 0f
    private var dragX = 0f
    private var dragY = 0f
    private var dragging = false
    var edge = savedEdge
        private set(value) {
            if (field == value) return
            field = value
            rack.updateAxis()
        }

    init {
        contentDescription = "拖动工具栏"
        isClickable = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }

    override fun onDraw(canvas: Canvas) {
        paint.color = UiKit.color(context, if (dragging) R.color.brand else R.color.icon_dim)
        val step = resources.displayMetrics.density * 5f
        for (row in -1..1) for (column in 0..1) {
            val x = if (width > height) row.toFloat() else column - .5f
            val y = if (width > height) column - .5f else row.toFloat()
            canvas.drawCircle(width / 2f + x * step, height / 2f + y * step, step * .27f, paint)
        }
    }

    private fun nearEdge(host: View, x: Float, y: Float, dx: Float, dy: Float): RackEdge {
        val rightGap = host.width - dragX - startWidth
        val nearRight = dx > snap && host.width - startWidth > 2 * release &&
            rightGap <= if (edge == RackEdge.RIGHT) snap else gap
        val horizontal = if (nearRight) 0f else minOf(x, host.width - x)
        val vertical = minOf(y, host.height - y)
        if (horizontal <= snap && (vertical > snap || abs(dx) > abs(dy))) {
            return if (nearRight || x >= host.width / 2f) RackEdge.RIGHT else RackEdge.LEFT
        }
        if (vertical <= snap) return if (y < host.height / 2f) RackEdge.TOP else RackEdge.BOTTOM
        val distance = when (edge) {
            RackEdge.LEFT -> x
            RackEdge.RIGHT -> host.width - x
            RackEdge.TOP -> y
            RackEdge.BOTTOM -> host.height - y
            RackEdge.FREE -> return RackEdge.FREE
        }
        return if (distance < release) edge else RackEdge.FREE
    }

    private fun travel(total: Int, size: Int) = (total - size - 2 * gap).coerceAtLeast(0f)

    fun position() {
        val host = rack.parent as? View ?: return
        if (!isShown || host.width == 0 || host.height == 0 || rack.width == 0) return
        val w = travel(host.width, rack.width)
        val h = travel(host.height, rack.height)
        rack.x = when (edge) {
            RackEdge.LEFT -> gap
            RackEdge.RIGHT -> gap + w
            else -> if (dragging) dragX.coerceIn(gap, gap + w) else gap + w * fractionX
        }
        rack.y = when (edge) {
            RackEdge.TOP -> gap
            RackEdge.BOTTOM -> gap + h
            else -> if (dragging) dragY.coerceIn(gap, gap + h) else gap + h * fractionY
        }
    }

    private fun finish(cancel: Boolean) {
        pointer = -1
        parent?.requestDisallowInterceptTouchEvent(false)
        if (!dragging) return
        if (cancel) {
            dragging = false
            edge = savedEdge
            position()
            moved()
            invalidate()
            return
        }
        rack.doOnLayout {
            val host = rack.parent as? View ?: return@doOnLayout
            if (!dragging || pointer != -1) return@doOnLayout
            position()
            val w = travel(host.width, rack.width)
            val h = travel(host.height, rack.height)
            savedEdge = edge
            fractionX = if (w > 0f) ((rack.x - gap) / w).coerceIn(0f, 1f) else .5f
            fractionY = if (h > 0f) ((rack.y - gap) / h).coerceIn(0f, 1f) else .5f
            Prefs.saveFloatingRack(edge.name, fractionX, fractionY)
            dragging = false
            invalidate()
            moved()
        }
    }

    override fun performClick() = super.performClick()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val host = rack.parent as? View ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pointer = event.getPointerId(0)
                downX = event.rawX
                downY = event.rawY
                startX = rack.x
                startY = rack.y
                startWidth = rack.width
                val grab = pointIn(rack, event.x, event.y)
                grabX = grab.x
                grabY = grab.y
                parent.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                finish(true)
                return true
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) != pointer) return true
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> Unit
            else -> return true
        }
        val i = event.findPointerIndex(pointer)
        if (i < 0) return true
        val dx = event.getRawX(i) - downX
        val dy = event.getRawY(i) - downY
        if (!dragging && abs(dx) + abs(dy) > slop) {
            dragging = true
            invalidate()
        }
        if (dragging) {
            dragX = startX + dx
            dragY = startY + dy
            edge = nearEdge(host, dragX + grabX, dragY + grabY, dx, dy)
            position()
            moved()
        }
        if (event.actionMasked != MotionEvent.ACTION_MOVE) {
            if (!dragging) performClick()
            finish(false)
        }
        return true
    }
}
