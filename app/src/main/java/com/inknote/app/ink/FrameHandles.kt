package com.inknote.app.ink

import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.min

/** Move, corner resize and edge resize share hit testing in screen pixels. */
internal object FrameHandles {
    const val MOVE = 0
    const val ROTATE = 5
    const val LEFT = 6
    const val TOP = 7
    const val RIGHT = 8
    const val BOTTOM = 9
    const val ROTATE_OFFSET = 34f

    fun hit(r: RectF, x: Float, y: Float, density: Float, rotation: Boolean, slop: Float): Int? {
        val cx = r.centerX()
        val cy = r.centerY()
        val hw = r.width() / 2
        val hh = r.height() / 2
        val dx = abs(x - cx)
        val dy = abs(y - cy)
        val radius = 20f * density
        val ex = abs(dx - hw)
        val ey = abs(dy - hh)
        val top = r.top - y
        if (rotation && top > ROTATE_OFFSET * density / 2 &&
            dx*dx + (top - ROTATE_OFFSET*density)*(top - ROTATE_OFFSET*density) <= radius*radius) return ROTATE

        // A short line or a tiny selection still needs a usable centre and four distinct edges.
        val side = ex <= radius && (dx >= hw || dx >= hw - min(radius,hw*.42f))
        val end = ey <= radius && (dy >= hh || dy >= hh - min(radius,hh*.42f))
        if (side && end && ex*ex + ey*ey <= radius*radius) {
            return (if (x < cx) 1 else 2) + (if (y < cy) 0 else 2)
        }
        if (side && dy <= hh) return if (x < cx) LEFT else RIGHT
        if (end && dx <= hw) return if (y < cy) TOP else BOTTOM
        return if (dx <= hw + slop*density && dy <= hh + slop*density) MOVE else null
    }
}
