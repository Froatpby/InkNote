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
    // Dragging and restyling preserve order. Keep only the edited slots, so
    // repeated moves of one excerpt do not retain hundreds of page copies.
    class Replace(val page: Page, val positions: IntArray,
                  val before: List<PageItem>, val after: List<PageItem>) : Change()
    class Items(val page: Page, val before: List<PageItem>, val after: List<PageItem>) : Change()
    class Erase(val edits: List<Items>) : Change()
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
    // A move is a single entry on both timelines. Do not restore an old
    // page snapshot over newer work in the other notebook.
    private class Entry(val change: Change, val partner: UndoManager? = null, val token: Any? = null)
    private val undoStack = ArrayDeque<Entry>()
    private val redoStack = ArrayDeque<Entry>()
    var onChanged: (() -> Unit)? = null
    internal var busy: () -> Boolean = { false }

    private fun ready(entry: Entry?, undo: Boolean): Boolean {
        entry ?: return false
        val other = entry.partner ?: return true
        val top = if (undo) other.undoStack.lastOrNull() else other.redoStack.lastOrNull()
        return top?.token === entry.token
    }

    internal val hasSharedMoves get() =
        undoStack.any { it.partner != null } || redoStack.any { it.partner != null }

    val canUndo get() = ready(undoStack.lastOrNull(), true)
    val canRedo get() = ready(redoStack.lastOrNull(), false)

    private fun notifyBoth(other: UndoManager?) {
        onChanged?.invoke()
        other?.onChanged?.invoke()
    }

    // Discard dependent snapshots on the far side if a branch is abandoned,
    // the history limit is reached, or the other pane is closed.
    private fun trim(stack: ArrayDeque<Entry>, undo: Boolean, count: Int) {
        repeat(count) {
            val entry = stack.removeFirst()
            val other = entry.partner ?: return@repeat
            val peer = if (undo) other.undoStack else other.redoStack
            val cut = peer.indexOfFirst { it.token === entry.token }
            if (cut >= 0) repeat(cut + 1) { peer.removeFirst() }
            other.onChanged?.invoke()
        }
    }

    private fun append(entry: Entry) {
        trim(redoStack, false, redoStack.size)
        undoStack.addLast(entry)
        if (undoStack.size > 300) trim(undoStack, true, 1)
    }

    fun push(c: Change) {
        val partner = undoStack.lastOrNull()?.partner
        append(Entry(c))
        notifyBoth(partner)
    }

    internal fun pushMove(here: Change.Items, other: UndoManager, there: Change.Items) {
        require(other !== this)
        val token = Any()
        append(Entry(here, other, token))
        other.append(Entry(there, this, token))
        notifyBoth(other)
    }

    internal fun replaceLastStroke(previous: Change.AddStroke, next: Change.AddStroke): Boolean {
        if (undoStack.lastOrNull()?.change !== previous || redoStack.isNotEmpty() ||
            previous.page !== next.page || previous.index != next.index) return false
        undoStack[undoStack.lastIndex] = Entry(next)
        return true
    }

    private fun transfer(undo: Boolean): Boolean {
        val stack = if (undo) undoStack else redoStack
        val entry = stack.lastOrNull() ?: return false
        if (!ready(entry, undo)) return false
        val peer = entry.partner
        val previouslyAvailable = (if (undo) redoStack else undoStack).lastOrNull()?.partner
        if (peer != null && peer.busy()) return false
        fun step(manager: UndoManager) {
            val from = if (undo) manager.undoStack else manager.redoStack
            val to = if (undo) manager.redoStack else manager.undoStack
            val action = from.removeLast()
            to.addLast(action)
            manager.apply(action.change, undo)
        }
        step(this)
        if (peer != null) step(peer)
        notifyBoth(peer ?: stack.lastOrNull()?.partner ?: previouslyAvailable)
        return true
    }

    fun undo() = transfer(true)
    fun redo() = transfer(false)

    fun clear() {
        trim(undoStack, true, undoStack.size)
        trim(redoStack, false, redoStack.size)
        onChanged?.invoke()
    }
}
