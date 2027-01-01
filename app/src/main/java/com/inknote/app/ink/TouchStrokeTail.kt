package com.inknote.app.ink

import com.inknote.app.model.Page
import com.inknote.app.model.StrokeKind
import kotlin.math.abs
import kotlin.math.hypot

internal class TouchStrokeTail(
    val change: Change.AddStroke,
    private val liftedAt: Long,
    private val device: Int,
    private val scale: Float,
) {
    private val version = change.page.version
    private val points = change.stroke.points
    val x = points[points.size - 3]
    val y = points[points.size - 2]
    private var gapX = 0f
    private var gapY = 0f
    private var gap = 0f
    var confirmed = false
        private set

    fun current(page: Page): Boolean = page === change.page && page.version == version &&
        page.items.lastIndex == change.index && page.items.lastOrNull() === change.stroke &&
        page.canEdit(change.stroke) && page.currentLayer == change.stroke.layer

    fun startsNear(page: Page, kind: StrokeKind, color: Int, width: Float, time: Long,
                   deviceId: Int, zoom: Float, density: Float, startX: Float, startY: Float): Boolean {
        val stroke = change.stroke
        if (time - liftedAt !in 0L..80L || deviceId != device || zoom != scale ||
            kind != stroke.kind || color != stroke.color || width != stroke.width || !current(page)) return false
        val toDp = scale / density
        gapX = (startX - x) * toDp
        gapY = (startY - y) * toDp
        gap = hypot(gapX, gapY)
        if (gap !in 0.4f..18f) return false
        for (i in points.size - 6 downTo 0 step 3) {
            val dx = (x - points[i]) * toDp
            val dy = (y - points[i + 1]) * toDp
            val length = hypot(dx, dy)
            if (length >= 4f || i == 0) return length >= 2.5f && aligned(dx, dy, length)
        }
        return false
    }

    fun observe(dx: Float, dy: Float, elapsed: Long): Boolean {
        if (confirmed) return true
        if (elapsed !in 0L..80L) return false
        val length = hypot(dx, dy)
        if (length < 2.5f) return true
        confirmed = aligned(dx, dy, length)
        return confirmed
    }

    private fun aligned(dx: Float, dy: Float, length: Float): Boolean {
        val forward = dx * gapX + dy * gapY
        val lateral = abs(dx * gapY - dy * gapX)
        return forward >= 0.91f * length * gap && lateral <= (1.25f + 0.10f * gap) * length
    }
}
