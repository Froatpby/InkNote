package com.inknote.app.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.inknote.app.R
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.PageRenderer

internal fun View.originIn(parent: View): PointF = pointIn(parent, 0f, 0f)

internal class DropPreview(ctx: Context) : View(ctx) {
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = UiKit.dpF(ctx, 2f)
    }
    private val transform = Matrix()
    private val point = FloatArray(2)
    private val axes = FloatArray(9)
    private val paneBounds = RectF()
    private var angle = 0f
    private var swapped = false
    private val target = RectF()
    private val bounds = RectF()
    private val handles = RectF()
    private var source: InkCanvasView? = null
    private var selection: InkCanvasView.Selection? = null
    private var landingView: InkCanvasView? = null
    private var landingItem: InkCanvasView.Selection? = null
    private var animator: ValueAnimator? = null
    private val ready = { invalidate() }
    private var darkPaper = false

    init { visibility = INVISIBLE }

    inline fun track(
        from: InkCanvasView, receiver: InkCanvasView?, s: InkCanvasView.Selection,
        x: Float, y: Float, grip: PointF, vertical: Boolean, towardStart: Boolean,
        drop: Boolean, floating: Boolean = false, transfer: (PointF?) -> Boolean,
    ): Boolean {
        from.matrixTo(this, transform)
        point[0] = x
        point[1] = y
        transform.mapPoints(point)
        paneBounds.set(0f, 0f, from.width.toFloat(), from.height.toFloat())
        transform.mapRect(paneBounds)
        val axis = point[if (vertical) 1 else 0]
        val edge = if (vertical) {
            if (towardStart) paneBounds.top else paneBounds.bottom
        } else if (towardStart) paneBounds.left else paneBounds.right
        val crossed = if (floating) !paneBounds.contains(point[0], point[1])
            else if (towardStart) axis < edge else axis >= edge
        val w = s.bounds.width() * from.scale
        val h = s.bounds.height() * from.scale
        val left = x - grip.x * w
        val top = y - grip.y * h
        bounds.set(left, top, left + w, top + h)
        transform.mapRect(bounds)
        val start = if (vertical) bounds.top else bounds.left
        val end = if (vertical) bounds.bottom else bounds.right
        val near = if (floating) !paneBounds.contains(bounds)
            else if (towardStart) start <= edge + frame.strokeWidth*6 else end >= edge - frame.strokeWidth*6
        if (!crossed && (drop || !near)) {
            endDrag()
            return false
        }

        if (selection !== s) {
            translationZ = if (floating) UiKit.dpF(context, 12f) else 0f
            transform.getValues(axes)
            angle = Math.toDegrees(kotlin.math.atan2(axes[Matrix.MSKEW_Y], axes[Matrix.MSCALE_X]).toDouble()).toFloat()
            swapped = kotlin.math.abs(axes[Matrix.MSKEW_Y]) > .5f
            selection = s
            source = from
            darkPaper = from.notebook?.pages?.getOrNull(s.page)?.let { PageRenderer.isDark(it.bgColor) } ?: false
            frame.color = UiKit.color(context,R.color.brand)
        }
        target.setEmpty()
        if (crossed && receiver != null && receiver.isShown) {
            matrixTo(receiver, transform).mapPoints(point)
            if (receiver.acceptsDrop(point[0], point[1])) {
                target.set(0f, 0f, receiver.width.toFloat(), receiver.height.toFloat())
                receiver.matrixTo(this, transform).mapRect(target)
            }
        }
        visibility = VISIBLE
        if (drop) {
            val at = if (target.isEmpty) null else PointF(point[0], point[1])
            if (transfer(at) && receiver != null) settle(receiver)
            else if (from.selection === s) settle(from)
        }
        invalidate()
        return true
    }

    fun endDrag() {
        if (animator == null && selection != null) clear()
    }

    private fun settle(view: InkCanvasView) {
        val item = view.selection ?: return
        val end = view.selectionScreenRect(item)
        view.matrixTo(this, transform).mapRect(end)
        target.setEmpty()
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow ||
            (kotlin.math.abs(end.left-bounds.left) < 1f && kotlin.math.abs(end.top-bounds.top) < 1f &&
                kotlin.math.abs(end.right-bounds.right) < 1f && kotlin.math.abs(end.bottom-bounds.bottom) < 1f)) return
        val start = RectF(bounds)
        landingView = view
        landingItem = item
        view.setLanding(item,true)
        val anim = ValueAnimator.ofFloat(0f,1f)
        animator = anim
        anim.duration = 140
        anim.interpolator = DecelerateInterpolator()
        anim.addUpdateListener {
            if (view.selection !== item || !view.isShown) { clear(); return@addUpdateListener }
            val f = it.animatedFraction
            bounds.set(start.left+(end.left-start.left)*f, start.top+(end.top-start.top)*f,
                start.right+(end.right-start.right)*f, start.bottom+(end.bottom-start.bottom)*f)
            invalidate()
        }
        anim.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (animator === animation) clear()
            }
        })
        anim.start()
    }

    fun clear() {
        val current = animator
        animator = null
        current?.cancel()
        val item = landingItem
        if (item != null) landingView?.setLanding(item,false)
        landingItem = null
        landingView = null
        visibility = INVISIBLE
        if (source?.inputInProgress != true) selection?.releasePreview()
        source = null
        selection = null
    }

    override fun onDetachedFromWindow() {
        clear()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val s = selection ?: return
        val from = source ?: return
        if (s.bounds.isEmpty || landingView?.selection !== landingItem) return
        if (!target.isEmpty) canvas.drawRect(target,frame)
        val scale = (if (swapped) bounds.height() else bounds.width()) / s.bounds.width()
        val scaleY = (if (swapped) bounds.width() else bounds.height()) / s.bounds.height()
        canvas.save()
        canvas.translate(bounds.centerX(), bounds.centerY())
        canvas.rotate(angle)
        canvas.scale(scale, scaleY)
        canvas.translate(-s.bounds.centerX(), -s.bounds.centerY())
        s.drawMoving(canvas,from.dir,darkPaper,scale,ready)
        canvas.restore()
        handles.set(bounds)
        from.drawSelectionFrame(canvas,handles,s.rotatable)
    }
}
