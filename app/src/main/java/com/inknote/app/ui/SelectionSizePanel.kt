package com.inknote.app.ui

import android.content.res.ColorStateList
import android.graphics.Rect
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams as Box
import android.widget.PopupWindow
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.R
import com.inknote.app.ink.InkCanvasView
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.roundToInt

internal fun View.selectionSizePanel(canvas: InkCanvasView): PopupWindow? {
    val edit = canvas.beginSizing() ?: return null
    val ctx = context
    fun dp(v: Int) = UiKit.dp(ctx, v.toFloat())
    val brand = UiKit.color(ctx, R.color.brand)
    val textMode = edit.isText
    val title = if (textMode) "文字字号" else "笔画粗细"
    val ticksPerPoint = if (textMode) 1 else 10
    val format = DecimalFormat("0.##", DecimalFormatSymbols(Locale.ROOT))
    fun display(value: Float) = format.format(value)
    val original = when {
        !edit.mixedSizes -> "原值 " + display(edit.initial) + " pt"
        textMode -> "多种字号"
        else -> "多种粗细"
    }
    val panel = ActionPanel(ctx)
    val body = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        isFocusableInTouchMode = true
        setPadding(dp(6), dp(4), dp(6), dp(4))
    }
    lateinit var popup: PopupWindow
    var confirmed = false
    val header = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    val status = TextView(ctx).apply {
        text = original
        textSize = 12f
        setTextColor(UiKit.color(ctx, R.color.icon_dim))
    }
    header.addView(LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(7), 0, 0, 0)
        addView(TextView(ctx).apply {
            text = title
            textSize = 15f
            paint.isFakeBoldText = true
            setTextColor(UiKit.color(ctx, R.color.icon))
        })
        addView(status)
    }, Box(0, -2, 1f))
    header.addView(ctx.command("取消") { popup.dismiss() })
    val applyButton = ctx.command("应用") {
        confirmed = true
        popup.dismiss()
    }.apply {
        background = UiKit.rippleRound(ctx, brand, 18f)
        setTextColor(UiKit.color(ctx, R.color.bar))
        isEnabled = !edit.mixedSizes
        alpha = if (isEnabled) 1f else .4f
    }
    header.addView(applyButton, Box(dp(58), dp(36)))
    body.addView(header)

    val number = EditText(ctx).apply {
        contentDescription = "输入$title，单位 pt"
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        gravity = Gravity.CENTER
        textSize = 19f
        paint.isFakeBoldText = true
        setTextColor(brand)
        background = UiKit.roundBg(UiKit.color(ctx, R.color.tool_sel), dp(10).toFloat())
        setPadding(dp(4), 0, dp(4), 0)
        setSelectAllOnFocus(true)
        if (edit.mixedSizes) hint = "输入数值" else setText(display(edit.initial))
        setOnEditorActionListener { _, action, _ ->
            if (action != EditorInfo.IME_ACTION_DONE) false else {
                if (applyButton.isEnabled) applyButton.performClick()
                true
            }
        }
    }
    val slider = SeekBar(ctx).apply {
        min = (edit.minimum * ticksPerPoint).roundToInt()
        max = (edit.maximum * ticksPerPoint).roundToInt()
        progress = (edit.initial * ticksPerPoint).roundToInt()
        contentDescription = title
        progressTintList = ColorStateList.valueOf(brand)
        thumbTintList = ColorStateList.valueOf(brand)
    }

    var updating = false
    var current = edit.initial
    fun preview(points: Float, typed: Boolean = false) {
        current = points
        updating = true
        if (!typed) {
            number.setText(display(points))
            if (number.hasFocus()) number.selectAll()
        }
        slider.progress = (points * ticksPerPoint).roundToInt()
        updating = false
        status.text = original
        status.setTextColor(UiKit.color(ctx, R.color.icon_dim))
        applyButton.isEnabled = true
        applyButton.alpha = 1f
        canvas.previewSizing(edit, points)
    }
    number.doAfterTextChanged { editable ->
        if (updating) return@doAfterTextChanged
        val raw = editable.toString().replace(',', '.')
        val points = raw.toFloatOrNull()
        val precise = raw.substringAfter('.', "").length <= 2
        if (points != null && points in edit.minimum..edit.maximum && precise) {
            preview(points, typed = true)
        } else {
            applyButton.isEnabled = false
            applyButton.alpha = .4f
            status.text = if (!precise) "最多两位小数" else display(edit.minimum) + "–" + display(edit.maximum) + " pt"
            status.setTextColor(UiKit.color(ctx, R.color.danger))
            canvas.finishSizing(edit, false)
        }
    }
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, value: Int, user: Boolean) {
            if (!updating) preview(value.toFloat() / ticksPerPoint)
        }
        override fun onStartTrackingTouch(bar: SeekBar) {}
        override fun onStopTrackingTouch(bar: SeekBar) {}
    })

    val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    fun adjust(label: String, delta: Int) = ctx.command(label) {
        val next = ((current * 100).roundToInt() + delta * 100 / ticksPerPoint) / 100f
        preview(next.coerceIn(edit.minimum, edit.maximum))
    }.apply {
        contentDescription = if (delta > 0) "增大$title" else "减小$title"
        textSize = 21f
        background = UiKit.rippleRound(ctx, UiKit.color(ctx, R.color.desk), 18f)
    }
    row.addView(adjust("−", -1), Box(dp(44), dp(40)))
    row.addView(number, Box(0, dp(40), 1f).apply { marginStart = dp(10) })
    row.addView(TextView(ctx).apply {
        setText(R.string.point_unit)
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(brand)
    }, Box(dp(36), -1))
    row.addView(adjust("+", 1), Box(dp(44), dp(40)))
    body.addView(row, Box(-1, dp(56)))
    body.addView(slider, Box(-1, dp(40)))
    val presets = LinearLayout(ctx)
    val options = when {
        textMode -> listOf(12f, 16f, 18f, 24f, 32f, 48f)
        edit.highlighterOnly -> listOf(6f, 8f, 13f, 19f, 27f, 36f)
        else -> listOf(.5f, .7f, 1f, 1.5f, 2f, 3f)
    }
    for (n in options) {
        presets.addView(ctx.command(display(n)) { preview(n) }.apply {
            contentDescription = display(n) + " pt"
            setPadding(0, 0, 0, 0)
            textSize = 13f
        }, Box(0, dp(40), 1f))
    }
    presets.background = UiKit.roundBg(UiKit.color(ctx, R.color.desk), dp(12).toFloat())
    body.addView(presets)
    panel.content(body)
    val selection = Rect().also { canvas.selectionScreenRect(edit.source).roundOut(it) }
    val pos = IntArray(2).also { canvas.getLocationOnScreen(it) }
    selection.offset(pos[0], pos[1])
    popup = panel.show(this, selection, acceptsInput = true) {
        alpha = 1f
        canvas.finishSizing(edit, confirmed)
    }
    alpha = 0f
    return popup
}
