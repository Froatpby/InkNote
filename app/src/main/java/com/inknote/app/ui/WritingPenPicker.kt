package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.view.ViewCompat
import androidx.core.widget.TextViewCompat
import com.inknote.app.R
import com.inknote.app.ink.Tool
import com.inknote.app.ink.tool
import com.inknote.app.model.StrokeKind

internal val Tool.sheetButton: Tool get() = if (kind == null) this else Tool.PEN

internal fun Activity.sheetToolButton(tool: Tool, label: String, select: (Tool) -> Unit): TextView {
    if (tool != Tool.PEN) return pill(label) { select(tool) }
    return UiKit.pillText(this, label).apply {
        val size = UiKit.dp(context, 14f)
        val arrow = AppCompatResources.getDrawable(context, R.drawable.ic_down)?.mutate()?.apply {
            setBounds(0, 0, size, size)
        }
        setCompoundDrawablesRelative(null, null, arrow, null)
        TextViewCompat.setCompoundDrawableTintList(this, ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf()),
            intArrayOf(UiKit.color(context, R.color.bar), UiKit.color(context, R.color.icon))
        ))
        bindWritingPen { selected ->
            text = if (selected == Tool.PEN) label else selected.kind?.label ?: label
            select(selected)
        }
    }
}

internal fun View.bindWritingPen(select: (Tool) -> Unit) {
    var current = StrokeKind.PEN
    fun describe() {
        tooltipText = "${current.label}，再次轻点或长按换笔"
        ViewCompat.setStateDescription(this, tooltipText)
    }
    fun choose() {
        val kinds = StrokeKind.entries
        AlertDialog.Builder(context).setTitle("选择笔型")
            .setSingleChoiceItems(kinds.map { it.label }.toTypedArray(), current.ordinal) { dialog, index ->
                current = kinds[index]
                describe()
                dialog.dismiss()
                select(current.tool)
            }
            .setNegativeButton("取消", null).show()
    }
    describe()
    setOnClickListener { if (isSelected) choose() else select(current.tool) }
    setOnLongClickListener { choose(); true }
}
