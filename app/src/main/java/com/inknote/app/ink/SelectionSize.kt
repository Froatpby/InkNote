package com.inknote.app.ink

import android.graphics.Canvas
import android.graphics.RectF
import com.inknote.app.model.Page
import com.inknote.app.model.PageItem
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.TextItem

internal class SelectionSize(val source: InkCanvasView.Selection, val page: Page) {
    val isText = source.items.any { it is TextItem }
    val affected = source.items.filterTo(linkedSetOf()) { if (isText) it is TextItem else it is Stroke }
    val highlighterOnly = affected.all { it is Stroke && it.kind == StrokeKind.HIGHLIGHTER }
    val minimum = when {
        isText -> TextItem.MIN_SIZE.toFloat()
        highlighterOnly -> 6f
        else -> .5f
    }
    val maximum = when {
        isText -> TextItem.MAX_SIZE.toFloat()
        else -> affected.maxOf { (it as Stroke).kind.maxWidth }
    }

    private fun points(item: PageItem) = if (item is TextItem) item.fontSize else (item as Stroke).width
    val initial = points(affected.first())
    val mixedSizes = affected.any { points(it) != initial }
    private var value = initial
    private val frame = RectF()
    private val otherBounds = RectF().apply {
        if (isText) for (item in source.items) if (item !is TextItem) union(item.bounds)
    }
    private var preview: Map<PageItem, PageItem>? = null

    fun change(size: Float) {
        if (size == value) return
        value = size
        preview = null
    }

    private fun resized() = preview ?: affected.associateWith { old ->
        when {
            points(old) == value -> old
            old is TextItem -> old.with(fontSize = value).also { PageRenderer.layoutText(it) }
            else -> (old as Stroke).withWidth(value)
        }
    }.also { preview = it }

    fun hasChange() = mixedSizes || value != initial

    fun applyTo(item: PageItem) = resized()[item] ?: item

    fun draw(c: Canvas, scale: Float): RectF {
        frame.set(otherBounds)
        val dark = PageRenderer.isDark(page.bgColor)
        val minimumWidth = PageRenderer.minimumScreenWidth(scale)
        for (item in resized().values) {
            PageRenderer.drawItem(c, item, null, darkPaper = dark, minInkWidth = minimumWidth)
            frame.union(item.bounds)
        }
        return frame
    }
}
