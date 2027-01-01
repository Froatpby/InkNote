package com.inknote.app.ui

import android.graphics.RectF
import android.view.View
import android.widget.TextView
import com.inknote.app.R
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.model.Page

internal class CropContinuation(private val onChanged: () -> Unit) {
    private class First(val canvas: InkCanvasView, val index: Int, val page: Page, val rect: RectF)
    private var first: First? = null
    private var keepingFirst = false

    val current get() = first?.canvas
    val firstPageIndex get() = first?.index

    fun showStatus(canvas: InkCanvasView?, hint: TextView, join: TextView, idle: String, hideIdle: Boolean = false) {
        val status = canvas?.cropStatus
        val saved = first
        val compact = hint.resources.configuration.screenWidthDp < 520
        val spanning = status != null && status.first != status.last
        val label = when {
            saved != null -> "撤回首段"
            status?.separate == true -> "只留本段"
            canvas != null && status != null && !spanning && status.first < canvas.pageCount - 1 -> "跨页续选"
            else -> null
        }
        join.visibility = if (label == null) View.GONE else View.VISIBLE
        if (label != null) join.text = label
        hint.visibility = if (hideIdle && !spanning) View.GONE else View.VISIBLE
        hint.text = when {
            status?.tooMany == true || saved != null && spanning -> "一次最多两页"
            saved != null -> hint.context.getString(R.string.capture_continuation, saved.index + 1)
            status == null || canvas.pageCount < 2 -> idle
            spanning && compact -> "自动拼接"
            spanning -> hint.context.getString(R.string.capture_joined, status.first + 1, status.last + 1)
            compact -> hint.context.getString(R.string.capture_selected, status.first + 1)
            else -> hint.context.getString(R.string.capture_adjacent, status.first + 1)
        }
    }

    fun clear() {
        if (first == null) return
        first = null
        onChanged()
    }

    fun toggle(canvas: InkCanvasView, onInvalid: (String) -> Unit) {
        val saved = first
        if (saved != null) {
            clear()
            saved.canvas.clearCropFrame()
            if (saved.canvas.notebook?.pages?.getOrNull(saved.index) === saved.page)
                saved.canvas.scrollToPage(saved.index)
            return
        }
        if (canvas.cropStatus?.separate == true) {
            canvas.keepCurrentCropOnly()
            return
        }
        keepingFirst = true
        try {
            canvas.confirmCropCapture(onInvalid)
        } finally {
            keepingFirst = false
        }
    }

    fun error(canvas: InkCanvasView, index: Int): String? {
        val pages = canvas.notebook?.pages ?: return "当前文件已关闭"
        val saved = first
        return when {
            keepingFirst && index >= pages.lastIndex -> "已是最后一页，请直接完成摘录"
            saved == null -> null
            canvas !== saved.canvas -> "请在同一份文件中框选第二段"
            pages.getOrNull(saved.index) !== saved.page -> "原页面已改变，请撤回首段后重新框选"
            index <= saved.index -> "首段已保留，请在后面的页上框选第二段"
            else -> null
        }
    }

    fun accept(
        canvas: InkCanvasView,
        regions: List<Pair<Int, RectF>>,
        submit: (List<Pair<Int, RectF>>) -> Boolean,
    ): Boolean {
        if (keepingFirst && regions.size == 1) {
            val (index, rect) = regions.first()
            val page = canvas.notebook?.pages?.getOrNull(index) ?: return false
            first = First(canvas, index, page, RectF(rect))
            onChanged()
            canvas.scrollToPage(index + 1)
            return true
        }
        val saved = first ?: return submit(regions)
        if (regions.size != 1 || saved.canvas !== canvas) return false
        return submit(listOf(saved.index to saved.rect, regions.first()))
    }
}
