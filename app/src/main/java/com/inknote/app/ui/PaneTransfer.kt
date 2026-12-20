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

/** All split directions, even reversed panes, share one window coordinate system. */
internal fun View.originIn(parent: View): PointF {
    val pos = IntArray(2)
    getLocationInWindow(pos)
    val x = pos[0]; val y = pos[1]
    parent.getLocationInWindow(pos)
    return PointF((x-pos[0]).toFloat(), (y-pos[1]).toFloat())
}

/** A single preview covers the two canvases, their headers and the divider.
 * Keep the grab point under the pointer. Page fitting happens only on release. */
internal class DropPreview(ctx: Context) : View(ctx) {
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = UiKit.dpF(ctx, 2f)
    }
    private val origin = IntArray(2)
    private val location = IntArray(2)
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

    // Keep this view measured without forcing a new layout on the first move.
    init { visibility = INVISIBLE }

    inline fun track(
        from: InkCanvasView, receiver: InkCanvasView?, s: InkCanvasView.Selection,
        x: Float, y: Float, grip: PointF, vertical: Boolean, towardStart: Boolean,
        drop: Boolean, transfer: (PointF?) -> Boolean,
    ): Boolean {
        val axis = if (vertical) y else x
        val extent = if (vertical) from.height else from.width
        val crossed = if (towardStart) axis < 0 else axis >= extent
        val w = s.bounds.width() * from.scale
        val h = s.bounds.height() * from.scale
        val start = if (vertical) y - grip.y*h else x - grip.x*w
        val end = start + if (vertical) h else w
        val near = if (towardStart) start <= frame.strokeWidth*6 else end >= extent - frame.strokeWidth*6
        if (!crossed && (drop || !near)) {
            endDrag()
            return false
        }

        getLocationInWindow(origin)
        from.getLocationInWindow(location)
        val px = x + (location[0] - origin[0])
        val py = y + (location[1] - origin[1])
        val left = px - grip.x*w
        val top = py - grip.y*h
        bounds.set(left,top,left+w,top+h)
        if (selection !== s) {
            selection = s
            source = from
            darkPaper = from.notebook?.pages?.getOrNull(s.page)?.let { PageRenderer.isDark(it.bgColor) } ?: false
            frame.color = UiKit.color(context,R.color.brand)
        }
        target.setEmpty()
        if (crossed && receiver != null && receiver.isShown) {
            receiver.getLocationInWindow(location)
            val tx = (location[0] - origin[0]).toFloat()
            val ty = (location[1] - origin[1]).toFloat()
            if (receiver.acceptsDrop(px-tx,py-ty)) target.set(tx,ty,tx+receiver.width,ty+receiver.height)
        }
        visibility = VISIBLE
        if (drop) {
            val at = if (target.isEmpty) null else PointF(px-target.left,py-target.top)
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
        view.getLocationInWindow(location)
        end.offset((location[0]-origin[0]).toFloat(),(location[1]-origin[1]).toFloat())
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
        val scale = bounds.width()/s.bounds.width()
        canvas.save()
        canvas.translate(bounds.left,bounds.top)
        canvas.scale(scale,bounds.height()/s.bounds.height())
        canvas.translate(-s.bounds.left,-s.bounds.top)
        s.drawMoving(canvas,from.dir,darkPaper,scale,ready)
        canvas.restore()
        handles.set(bounds)
        from.drawSelectionFrame(canvas,handles,s.rotatable)
    }
}
