package com.inknote.app.ink

import com.inknote.app.model.LayoutMode
import com.inknote.app.model.Page
import kotlin.math.max

internal class PageFlow(private val pages: List<Page>, mode: LayoutMode, turns: Int) {
    val vertical = mode == LayoutMode.VERTICAL
    val stackOnY = vertical != (turns % 2 != 0)
    val reversed = if (vertical) turns >= 2 else turns == 1 || turns == 2
    private val paired = mode == LayoutMode.HORIZONTAL_DOUBLE
    val left = FloatArray(pages.size)
    val top = FloatArray(pages.size)
    val start = FloatArray(pages.size)
    val breadth = pages.maxOfOrNull { across(it.width, it.height) } ?: 1f
    val length: Float
    val maxSpan: Float

    init {
        var cursor = 0f
        var widest = 0f
        for (i in pages.indices) {
            val page = pages[i]
            val size = along(page.width, page.height)
            if (i > 0) cursor += when {
                !paired -> 18f
                i % 2 == 0 -> 32f
                else -> GUTTER
            }
            start[i] = cursor
            val origin = if (reversed) -cursor - size else cursor
            val inset = (breadth - across(page.width, page.height)) / 2f
            left[i] = if (stackOnY) inset else origin
            top[i] = if (stackOnY) origin else inset
            cursor += size
            widest = max(widest, cursor - start[group(i)])
        }
        length = cursor.coerceAtLeast(1f)
        maxSpan = widest.coerceAtLeast(1f)
    }

    fun along(x: Float, y: Float) = if (stackOnY) y else x
    fun across(x: Float, y: Float) = if (stackOnY) x else y
    fun directed(value: Float) = if (reversed) -value else value
    fun offset(value: Float, extent: Float) = if (reversed) extent - value else value
    fun group(index: Int) = if (paired) index / 2 * 2 else index
    fun size(index: Int) = pages[index].let { along(it.width, it.height) }

    fun centerOffset(index: Int, extent: Float, scale: Float): Float {
        val first = group(index)
        val last = if (paired && first + 1 < pages.size) first + 1 else first
        return (extent - (start[first] + start[last] + size(last)) * scale) / 2f
    }

    fun nearest(position: Float): Int {
        if (start.isEmpty()) return -1
        var lo = 0
        var hi = start.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (start[mid] <= position) lo = mid else hi = mid - 1
        }
        if (lo < start.lastIndex && position - (start[lo] + size(lo)) > start[lo + 1] - position) return lo + 1
        return lo
    }

    companion object {
        const val GUTTER = 4f
    }
}
