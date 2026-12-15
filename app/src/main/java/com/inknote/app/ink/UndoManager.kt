package com.inknote.app.ink

import com.inknote.app.model.Page
import com.inknote.app.model.PageItem
import com.inknote.app.model.Stroke
import com.inknote.app.model.Template

class PageGeometryState(
    val width: Float,
    val height: Float,
    val ml: Float,
    val mt: Float,
    val mr: Float,
    val mb: Float,
    val template: Template,
    val bg: Int,
    val items: List<PageItem>,
)

sealed class Change {
    class AddStroke(val page: Page, val stroke: Stroke, val index: Int) : Change()
    class Items(val page: Page, val before: List<PageItem>, val after: List<PageItem>) : Change()
    class Pages(val before: List<Page>, val after: List<Page>, val focusIndex: Int) : Change()
    class Props(
        val pages: List<Page>,
        val beforeTpl: List<Template>, val afterTpl: List<Template>,
        val beforeBg: List<Int>, val afterBg: List<Int>,
    ) : Change()
    class Margins(
        val pages: List<Page>,
        val before: List<PageGeometryState>,
        val after: List<PageGeometryState>,
    ) : Change()
}

class UndoManager(private val apply: (Change, Boolean) -> Unit) {
    private val undoStack = ArrayDeque<Change>()
    private val redoStack = ArrayDeque<Change>()
    var onChanged: (() -> Unit)? = null

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()

    fun push(c: Change) {
        undoStack.addLast(c)
        if (undoStack.size > 300) undoStack.removeFirst()
        redoStack.clear()
        onChanged?.invoke()
    }

    fun undo(): Boolean {
        val c = undoStack.removeLastOrNull() ?: return false
        apply(c, true)
        redoStack.addLast(c)
        onChanged?.invoke()
        return true
    }

    fun redo(): Boolean {
        val c = redoStack.removeLastOrNull() ?: return false
        apply(c, false)
        undoStack.addLast(c)
        onChanged?.invoke()
        return true
    }

    fun clear() { undoStack.clear(); redoStack.clear(); onChanged?.invoke() }
}
