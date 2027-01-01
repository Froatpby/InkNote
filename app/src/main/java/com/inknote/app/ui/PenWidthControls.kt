package com.inknote.app.ui

import android.text.InputType
import android.view.Gravity
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams as Box
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.R
import com.inknote.app.model.StrokeKind
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.roundToInt

internal fun LinearLayout.penWidthControls(
    kind: StrokeKind, initial: Float, widthDp: Int, done: () -> Unit, preview: (Float) -> Unit
) {
    val ctx = context
    fun dp(v: Int) = UiKit.dp(ctx, v.toFloat())
    val format = DecimalFormat("0.##", DecimalFormatSymbols(Locale.ROOT))
    val range = "${format.format(kind.minWidth)}–${format.format(kind.maxWidth)} pt"
    val brand = UiKit.color(ctx, R.color.brand)
    val dim = UiKit.color(ctx, R.color.icon_dim)
    val status = TextView(ctx).apply {
        text = ctx.getString(R.string.pen_width_limits,range)
        textSize = 12f
        setTextColor(dim)
        setPadding(0, 0, 0, dp(5))
    }
    val minimum = (kind.minWidth * 10).roundToInt()
    val slider = SeekBar(ctx).apply {
        max = (kind.maxWidth * 10).roundToInt() - minimum
        progress = (initial * 10).roundToInt() - minimum
        contentDescription = "笔画粗细"
    }
    var valid = true
    val number = EditText(ctx).apply {
        contentDescription = "输入笔画粗细，单位 pt"
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        gravity = Gravity.CENTER
        textSize = 18f
        setTextColor(brand)
        background = UiKit.roundBg(UiKit.color(ctx, R.color.tool_sel), dp(10).toFloat())
        setPadding(dp(4), 0, dp(4), 0)
        setText(format.format(initial))
        setSelectAllOnFocus(true)
        setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE && valid) done()
            action == EditorInfo.IME_ACTION_DONE
        }
    }
    var current = initial
    var beforeTyping = initial
    var updating = false
    fun show(value: Float, typed: Boolean = false) {
        updating = true
        current = value
        valid = true
        status.text = ctx.getString(R.string.pen_width_limits,range)
        status.setTextColor(dim)
        if (!typed) {
            beforeTyping = value
            number.setText(format.format(value))
            if (number.hasFocus()) number.selectAll()
        }
        slider.progress = (value * 10).roundToInt() - minimum
        updating = false
        preview(value)
    }
    number.doAfterTextChanged { editable ->
        if (updating) return@doAfterTextChanged
        val raw = editable.toString().replace(',', '.')
        val value = raw.toFloatOrNull()
        val precise = raw.substringAfter('.', "").length <= 2
        if (precise && value != null && value in kind.minWidth..kind.maxWidth) {
            show(value, typed = true)
        } else {
            show(beforeTyping, typed = true)
            valid = false
            status.text = if (!precise) "最多两位小数" else "请输入 $range"
            status.setTextColor(UiKit.color(ctx, R.color.danger))
        }
    }
    slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(bar: SeekBar, progress: Int, user: Boolean) {
            if (!updating) show((progress + minimum) / 10f)
        }
        override fun onStartTrackingTouch(bar: SeekBar) {}
        override fun onStopTrackingTouch(bar: SeekBar) {}
    })
    fun step(delta: Int) = ctx.command(if (delta < 0) "−" else "+") {
        val next = ((current * 100).roundToInt() + delta) / 100f
        show(next.coerceIn(kind.minWidth, kind.maxWidth))
    }.apply {
        contentDescription = if (delta < 0) "减小笔画粗细" else "增大笔画粗细"
        textSize = 20f
        background = UiKit.rippleRound(ctx, UiKit.color(ctx, R.color.desk), 18f)
    }
    isFocusableInTouchMode = true
    addView(status)
    val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    row.addView(step(-10), Box(dp(42), dp(40)))
    row.addView(number, Box(0, dp(40), 1f).apply { marginStart = dp(8) })
    row.addView(TextView(ctx).apply {
        setText(R.string.point_unit)
        textSize = 15f
        gravity = Gravity.CENTER
        setTextColor(brand)
    }, Box(dp(34), -1))
    row.addView(step(10), Box(dp(42), dp(40)))
    addView(row, Box(-1, dp(40)))
    addView(slider, Box(dp(widthDp), dp(42)))
}
