package com.inknote.app.model

import android.graphics.RectF
import kotlin.math.floor

/** Each item is stored once, in the smallest grid that fits its bounds.
 * A normal excerpt is wider than a handwriting cell. Keeping it in a second
 * grid avoids a full-page scan on boards made up mostly of clippings. */
internal class PageIndex {
    var size = 0
        private set
    private val grids = arrayOf(Grid(256f), Grid(512f), Grid(2048f))
    private val overflow = ArrayList<Int>()
    private var previous: List<PageItem>? = null

    private class Grid(val step: Float) {
        val cells = HashMap<Long, ArrayList<Int>>()
        private var left = 0
        private var top = 0
        private var right = -1
        private var bottom = -1

        private fun cell(value: Float) = floor(value / step).toInt()
        private fun key(x: Int, y: Int) =
            (x.toLong() shl 32) or ((y * 0x9e3779b9L) and 0xffffffffL)

        fun add(box: RectF, index: Int) {
            cells.getOrPut(key(cell(box.left),cell(box.top))) { ArrayList(2) }.add(index)
        }

        fun remove(box: RectF, index: Int): Boolean {
            val key = key(cell(box.left), cell(box.top))
            val bucket = cells[key] ?: return false
            if (!bucket.remove(index)) return false
            if (bucket.isEmpty()) cells.remove(key)
            return true
        }

        fun update(area: RectF): Boolean {
            if (cells.isEmpty()) return false
            val l = cell(area.left - step)
            val t = cell(area.top - step)
            val r = cell(area.right)
            val b = cell(area.bottom)
            if (l == left && t == top && r == right && b == bottom) return false
            left = l; top = t; right = r; bottom = b
            return true
        }

        fun gather(hits: ArrayList<Int>, limit: Int): Boolean {
            if (cells.isEmpty()) return true
            val cols = right.toLong() - left + 1
            val rows = bottom.toLong() - top + 1
            if (cols !in 1..4096L || rows !in 1..4096L || cols*rows > minOf(4096,limit)) return false
            for (y in top..bottom) for (x in left..right) {
                val bucket = cells[key(x,y)] ?: continue
                if (hits.size + bucket.size >= limit) return false
                hits.addAll(bucket)
            }
            return true
        }
    }

    private fun indexBounds(item: PageItem): RectF {
        val box = item.bounds
        if (item is TapeItem) {
            // Include the wider tap target used by tryToggleTapeAt.
            val pad = item.thickness * .05f + 4f
            box.inset(-pad,-pad)
        }
        return box
    }

    private fun add(item: PageItem, index: Int) {
        val box = indexBounds(item)
        val extent = maxOf(box.width(),box.height())
        val grid = if (item is TextItem && item.cachedLayout == null) null
            else grids.firstOrNull { it.step >= extent }
        if (grid == null) overflow.add(index) else grid.add(box,index)
    }

    fun replace(i: Int, old: PageItem, replacement: PageItem?): Boolean {
        if (i >= size || old === replacement) return true
        previous = null
        if (old is Stroke && replacement is Stroke && old.points === replacement.points &&
            old.width == replacement.width) return true
        val box = indexBounds(old)
        // A paragraph may have been measured after it entered overflow.
        if (grids.none { it.remove(box,i) } && !overflow.remove(i)) return false
        if (replacement != null) add(replacement,i)
        return true
    }

    // Buckets hold positions, so a large reorder falls back to a fresh index.
    // Appends are picked up lazily by query().
    fun reconcile(before: List<PageItem>, items: List<PageItem>): Boolean {
        if (before.size < size || size - items.size > 64) return false
        previous = null
        var changes = 0
        for (i in 0 until size) {
            val old = before[i]
            val replacement = items.getOrNull(i)
            if (old === replacement) continue
            if (++changes > 64 || !replace(i,old,replacement)) return false
        }
        size = minOf(size,items.size)
        return true
    }

    fun query(items: List<PageItem>, region: RectF): List<PageItem> {
        // At overview zoom a linear scan beats looking up thousands of cells.
        if (region.width() / 256f * (region.height() / 256f) > 4096f) return items
        var changed = size != items.size
        while (size < items.size) {
            add(items[size],size)
            size++
        }
        for (grid in grids) if (grid.update(region)) changed = true
        if (!changed) previous?.let { return it }
        previous = null
        val limit = items.size / 4
        if (overflow.size >= limit) return items
        val hits = ArrayList(overflow)
        for (grid in grids) if (!grid.gather(hits,limit)) return items
        hits.sort()
        return hits.map { items[it] }.also { previous = it }
    }
}
