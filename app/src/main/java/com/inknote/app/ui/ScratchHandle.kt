package com.inknote.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.appcompat.widget.AppCompatImageButton
import com.inknote.app.Prefs
import com.inknote.app.R
import kotlin.math.abs

internal class ScratchHandle(ctx: Context) : AppCompatImageButton(ctx) {
    private fun dp(n: Int) = UiKit.dp(context, n.toFloat())
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var preferredLeft = Prefs.getInt("scratchEdge", if (Themes.dock == 4) 0 else 1) == 0
    private var rack: View? = null
    var onLeft = preferredLeft
        private set
    private var fraction = Prefs.getFloat("scratchEdgeY", .54f).coerceIn(0f, 1f)
    private var downX = 0f
    private var downY = 0f
    private var startX = 0f
    private var startY = 0f
    private var dragging = false

    init {
        visibility = GONE
        layoutParams = FrameLayout.LayoutParams(dp(28), dp(48), Gravity.TOP or Gravity.START)
        contentDescription = "展开草稿纸"
        setImageResource(R.drawable.ic_scratch)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        backgroundTintList = null
        scaleType = ScaleType.FIT_CENTER
        elevation = dp(7).toFloat()
        tooltipText = "点按展开，长按关闭草稿纸"
    }

    private fun decorate() {
        val r = dp(13).toFloat()
        val rightRadius = if (onLeft || dragging) r else 0f
        val leftRadius = if (!onLeft || dragging) r else 0f
        val shape = UiKit.roundBg(UiKit.color(context, R.color.brand), r).apply {
            cornerRadii = floatArrayOf(leftRadius, leftRadius, rightRadius, rightRadius,
                rightRadius, rightRadius, leftRadius, leftRadius)
        }
        background = RippleDrawable(ColorStateList.valueOf(0x44ffffff), shape, null)
        setPadding(dp(if (onLeft) 3 else 5), 0, dp(if (onLeft) 5 else 3), 0)
    }

    fun showAtEdge() {
        dragging = false
        visibility = VISIBLE
        decorate()
        position()
    }

    private fun travel(host: View) = (host.height - layoutParams.height).coerceAtLeast(0).toFloat()

    fun avoidRack(view: View?) {
        rack = view
        position()
    }

    fun position() {
        val host = parent as? View ?: return
        if (dragging) return
        val w = layoutParams.width
        val h = layoutParams.height
        val range = travel(host)
        val inset = minOf(dp(76).toFloat(), range / 3f)
        val preferredY = (fraction * range).coerceIn(inset, range - inset)
        val obstacle = rack
        var left = preferredLeft
        var top = preferredY
        if (obstacle != null && obstacle.y < preferredY + h && obstacle.y + obstacle.height > preferredY) {
            val blocksLeft = obstacle.x < w
            val blocksRight = obstacle.x + obstacle.width > host.width - w
            if (blocksLeft && blocksRight) {
                val above = obstacle.y - h - dp(8)
                val below = obstacle.y + obstacle.height + dp(8)
                top = if (above >= 0 && (below > range || preferredY - above < below - preferredY)) above else below.coerceAtMost(range)
            } else if (blocksLeft || blocksRight) left = blocksRight
        }
        if (onLeft != left) {
            onLeft = left
            if (visibility == VISIBLE) decorate()
        }
        if (visibility != VISIBLE) return
        x = if (onLeft) 0f else (host.width - w).coerceAtLeast(0).toFloat()
        y = top
        if (systemGestureExclusionRects.isEmpty()) systemGestureExclusionRects = listOf(Rect(0, 0, w, h))
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) systemGestureExclusionRects = emptyList()
        else if (layoutParams != null) position()
    }

    override fun performClick(): Boolean = !dragging && visibility == VISIBLE && super.performClick()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val host = parent as? View ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.rawX
                downY = event.rawY
                startX = x
                startY = y
                dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (visibility != VISIBLE) return true
                val dx = event.rawX - downX
                val dy = event.rawY - downY
                if (!dragging && abs(dx) + abs(dy) > slop) {
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.onTouchEvent(cancel)
                    cancel.recycle()
                    dragging = true
                    decorate()
                    host.parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    x = (startX + dx).coerceIn(0f, (host.width - width).coerceAtLeast(0).toFloat())
                    y = (startY + dy).coerceIn(0f, travel(host))
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    preferredLeft = x + width / 2f < host.width / 2f
                    fraction = y / travel(host).coerceAtLeast(1f)
                    Prefs.putInt("scratchEdge", if (preferredLeft) 0 else 1)
                    Prefs.putFloat("scratchEdgeY", fraction)
                }
                host.parent?.requestDisallowInterceptTouchEvent(false)
                showAtEdge()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
