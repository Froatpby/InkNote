package com.inknote.app.ink

import android.graphics.Matrix
import android.graphics.RectF
import com.inknote.app.model.*

/** A cut moves whole objects only. A PDF's printed area never moves or resizes. */
internal class PageGap(private val page: Page, x: Float, val y: Float) {
    val column = RectF(0f, 0f, page.width, page.height)
    val original = geometry(page.items, page.height)
    private val moving = HashSet<PageItem>()
    private val minShift: Float
    private val maxShift: Float
    private val bottom: Float
    var shift = 0f
        private set

    init {
        val pdf = page.pdfIndex >= 0
        if (!page.isInfinite) require(column.contains(x, y)) { "请在纸张内拖动" }
        if (pdf) {
            when {
                x < page.marginLeft -> column.right = page.marginLeft
                x > page.width - page.marginRight -> column.left = page.width - page.marginRight
                y > page.height - page.marginBottom -> column.top = page.height - page.marginBottom
                y < page.marginTop -> column.bottom = page.marginTop
                else -> error("PDF 正文位置固定，请先扩展页边留白，再在留白内拖动")
            }
        }
        var above = if (page.isInfinite) -Float.MAX_VALUE else column.top
        var end = y
        for (item in page.items) {
            if (item is TextItem && item.cachedLayout == null) PageRenderer.layoutText(item)
            val r = item.bounds
            if (pdf && !RectF.intersects(column, r)) continue
            if (r.bottom <= y) { above = maxOf(above, r.bottom); continue }
            require(r.top >= y) { "分界线穿过了内容，请从两行之间开始拖动" }
            require(!pdf || column.contains(r)) { "留白中有跨栏内容，请先调整位置" }
            require(page.canEdit(item)) { "下方有锁定或隐藏的内容，请先在图层中检查" }
            moving.add(item)
            end = maxOf(end, r.bottom)
        }
        require(moving.isNotEmpty()) { "分界线下没有可移动的内容" }
        bottom = end
        minShift = (above - y).coerceAtMost(0f)
        maxShift = if (pdf) (column.bottom - end).coerceAtLeast(0f) else Float.MAX_VALUE
    }
    private fun geometry(items: List<PageItem>, height: Float) = PageGeometryState(page.width, height,
        page.marginLeft, page.marginTop, page.marginRight, page.marginBottom, page.template, page.bgColor, items)

    fun preview(delta: Float): PageGeometryState {
        shift = delta.coerceIn(minShift, maxShift)
        val matrix = Matrix().apply { setTranslate(0f, shift) }
        val items = original.items.map { item -> if (item in moving) item.transformed(matrix) else item }
        val height = if (page.isInfinite || page.pdfIndex >= 0 || shift <= 0f) page.height
            else maxOf(page.height, bottom + shift + 12f)
        return geometry(items, height)
    }
}
