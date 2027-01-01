package com.inknote.app.ui

import com.inknote.app.Prefs
import com.inknote.app.ink.Tool

private const val ORDER = "toolOrder"
private const val PINNED = "pinnedPens"
private const val LAST = "lastPinnedPen"
private val defaultPens = setOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.PENCIL)
private val defaultOrder = listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASSO, Tool.PENCIL,
    Tool.BALLPOINT, Tool.BRUSH, Tool.CHISEL, Tool.DASHED, Tool.HAND, Tool.TAPE, Tool.TEXT, Tool.LASER)

private fun savedTools(key: String) = Prefs.getString(key, "").split(',').mapNotNull { name ->
    defaultOrder.find { it.name == name }
}.distinct()

internal fun orderedTools() = (savedTools(ORDER) + defaultOrder).distinct()

internal fun pinnedPens(): Set<Tool> {
    val saved = savedTools(PINNED).filter { it.kind != null }
    if (saved.isNotEmpty()) return saved.toSet()
    val legacy = savedTools(ORDER).filter { it.kind != null }.take(4)
    return if (legacy.isEmpty()) defaultPens else legacy.toSet()
}

internal fun rackTools(order: List<Tool> = orderedTools(), pinned: Set<Tool> = pinnedPens()) =
    order.filter { it in pinned || it == Tool.ERASER || it == Tool.TAPE || it == Tool.LASER }

internal fun lastPinnedPen(): Tool = savedTools(LAST).firstOrNull { it.kind != null } ?: Tool.PEN

internal fun rememberPinnedPen(tool: Tool, fixed: List<Tool>) {
    if (tool.kind != null && tool in fixed && tool.name != Prefs.getString(LAST, "")) {
        Prefs.putString(LAST, tool.name)
    }
}

internal fun saveRackTools(order: List<Tool>, pinned: Set<Tool>) {
    Prefs.editTools {
        putString(ORDER, order.joinToString(",") { it.name })
        putString(PINNED, pinned.joinToString(",") { it.name })
        if (lastPinnedPen() !in pinned) remove(LAST)
    }
}

internal fun resetRackTools() {
    Prefs.editTools { remove(ORDER); remove(PINNED); remove(LAST) }
}
