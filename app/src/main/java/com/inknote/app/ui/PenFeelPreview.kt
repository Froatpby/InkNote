package com.inknote.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import com.inknote.app.R
import com.inknote.app.ink.PageRenderer
import com.inknote.app.ink.PenFeel
import com.inknote.app.ink.StrokeBuilder
import com.inknote.app.model.StrokeKind
import kotlin.math.PI
import kotlin.math.sin

/** Both the chart and the sample use the same force mapping as live ink. */
internal class PenFeelPreview @JvmOverloads constructor(ctx: Context, private val sample: Boolean = false) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val brand = Palette.current[R.color.brand]
    private val dim = Palette.current[R.color.icon_dim]
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val points = FloatArray(3 * 81)
    private var contact = -1f
    private val readings = if (sample) emptyArray() else Array(101) { "笔压 $it%" }
    var profile = PenFeel(StrokeKind.PEN)
        set(value) {
            field = value
            invalidate()
        }

    fun observe(event: MotionEvent) {
        val p = if ((event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_DOWN) &&
            event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) event.pressure else -1f
        if (contact != p) {
            contact = p
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(c: Canvas) {
        val p = profile
        val kind = p.kind
        val pad = if (sample) width * .13f else 17 * d
        val span = width - 2 * pad
        if (span <= 0) return
        val fixed = !kind.pressureSensitive || !p.pressure
        if (sample) {
            // Vary the simulated pressure across two sweeps. Keep the
            // demonstration out of the practice page and its undo history.
            val h = minOf(28 * d, height * .18f)
            for (i in 0..80) {
                val t = i / 80f
                val a = PI * (t * 4.5 - .25)
                points[3*i] = pad + span * t
                points[3*i+1] = height * .43f - h * sin(a).toFloat()
                points[3*i+2] = p.penForce(.52f - .47f * kotlin.math.cos(a).toFloat())
            }
            val line = fixed && !p.tip.tapered
            val hl = kind == StrokeKind.HIGHLIGHTER
            val w = (if (hl) 16f else 8f) * d
            StrokeBuilder.build(kind, points, 81, w, line, path, tip = p.tip)
            PageRenderer.drawStrokePath(c, path, kind, if (hl) 0x90ffda42.toInt() else brand,
                w, points[2], line, false)
            paint.color = dim
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 12 * d
            c.drawText("在这里试写", width * .5f, height * .43f + h + 25 * d, paint)
            return
        }
        val top = 14 * d
        val bottom = height - 28 * d
        if (bottom <= top) return
        fun y(t: Float) = bottom - (bottom - top) * StrokeBuilder.radius(kind, 2f,
            p.penForce(PenFeel.MIN_FORCE + t * (1f - PenFeel.MIN_FORCE)))
        paint.strokeWidth = d
        paint.color = Palette.current[R.color.bar_line]
        for (i in 0..4) {
            val x = pad + span * i / 4
            val y = bottom - (bottom - top) * i / 4
            c.drawLine(pad, y, width - pad, y, paint)
            c.drawLine(x, top, x, bottom, paint)
        }
        path.rewind()
        path.moveTo(pad, y(0f))
        for (i in 1..80) path.lineTo(pad + span * i / 80, y(i / 80f))
        paint.style = Paint.Style.STROKE
        paint.color = brand
        paint.strokeWidth = 2.25f * d
        paint.strokeCap = Paint.Cap.ROUND
        c.drawPath(path, paint)
        path.lineTo(width - pad, bottom)
        path.lineTo(pad, bottom)
        path.close()
        paint.style = Paint.Style.FILL
        paint.alpha = 20
        c.drawPath(path, paint)
        if (contact.isFinite() && contact >= 0f) {
            val pressure = ((contact - PenFeel.MIN_FORCE) / (1f - PenFeel.MIN_FORCE)).coerceIn(0f, 1f)
            val x = pad + span * pressure
            paint.color = brand
            c.drawCircle(x, y(pressure), 5 * d, paint)
            paint.color = Palette.current[R.color.bar]
            c.drawCircle(x, y(pressure), 2 * d, paint)
            paint.color = brand
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = 12 * d
            c.drawText(readings[(contact.coerceIn(0f, 1f) * 100 + .5f).toInt()], width / 2f, height - 9*d, paint)
        }
        paint.color = dim
        paint.textSize = 11 * d
        paint.textAlign = Paint.Align.LEFT
        c.drawText("轻压", pad, height - 9*d, paint)
        paint.textAlign = Paint.Align.RIGHT
        c.drawText("重压", width - pad, height - 9*d, paint)
    }
}
