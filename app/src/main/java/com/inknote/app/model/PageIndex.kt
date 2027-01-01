package com.inknote.app.model

import android.graphics.RectF
import java.util.BitSet
import kotlin.math.floor

internal class PageIndex(infinite: Boolean = true) {
    var size = 0
        private set
    private val grids = if (infinite) arrayOf(Grid(256f), Grid(512f), Grid(2048f))
        else arrayOf(Grid(48f), Grid(128f), Grid(512f))
    private val overflow = ArrayList<Int>()
    private val order = BitSet()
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
        if (grids.none { it.remove(box,i) } && !overflow.remove(i)) return false
        if (replacement != null) add(replacement,i)
        return true
    }

    fun updateLast(index: Int, previous: Stroke, items: List<PageItem>): Boolean {
        if (index != size - 1 || items.size !in index..size) return false
        if (!replace(index, previous, items.getOrNull(index))) return false
        size = items.size
        return true
    }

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
        if (hits.size >= 256 && hits.size >= items.size / 128) {
            order.clear()
            for (index in hits) order.set(index)
            val result = ArrayList<PageItem>(hits.size)
            var index = order.nextSetBit(0)
            while (index >= 0) {
                result.add(items[index])
                index = order.nextSetBit(index + 1)
            }
            previous = result
            return result
        }
        hits.sort()
        return hits.map { items[it] }.also { previous = it }
    }
}
