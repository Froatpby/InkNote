package com.inknote.app.ink

import com.inknote.app.model.ImageItem
import com.inknote.app.model.PageItem
import com.inknote.app.model.Stroke
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.TapeItem
import com.inknote.app.model.TextItem

internal enum class SelectionType(val label: String) {
    INK("手写"), TEXT("文字"), IMAGE("图片"), TAPE("胶带")
}

internal val PageItem.selectionType get() = when (this) {
    is Stroke -> SelectionType.INK
    is TextItem -> SelectionType.TEXT
    is ImageItem -> SelectionType.IMAGE
    is TapeItem -> SelectionType.TAPE
}

internal data class SelectionColor(val initial: Int, val mixed: Boolean)

internal fun InkCanvasView.Selection.inkColor(): SelectionColor? {
    var first: Int? = null
    var normal: Int? = null
    var mixed = false
    for (item in items) {
        val value = when (item) {
            is Stroke -> item.color
            is TextItem -> item.color
            is TapeItem -> item.color
            is ImageItem -> continue
        }
        if (first == null) first = value else if (first != value) mixed = true
        if (normal == null && (item !is Stroke || item.kind != StrokeKind.HIGHLIGHTER)) normal = value
        if (mixed && normal != null) break
    }
    return SelectionColor(normal ?: first ?: return null, mixed)
}
