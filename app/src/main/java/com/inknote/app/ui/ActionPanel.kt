package com.inknote.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.*
import android.widget.*
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.inknote.app.R

internal fun Context.command(label: String, icon: Int = 0, click: (View) -> Unit): TextView {
    val ctx = this
    return TextView(ctx).apply {
        text = label
        textSize = 14f
        isSingleLine = true
        gravity = Gravity.CENTER
        minHeight = UiKit.dp(ctx, 42f)
        val pad = UiKit.dp(ctx, 10f)
        setPadding(pad, 0, pad, 0)
        setTextColor(UiKit.color(ctx, R.color.icon))
        background = UiKit.rippleRound(ctx, Color.TRANSPARENT, 20f)
        if (icon != 0) {
            val size = UiKit.dp(ctx, 18f)
            val glyph = ContextCompat.getDrawable(ctx, icon)?.mutate()?.apply {
                setBounds(0, 0, size, size)
                setTint(currentTextColor)
            }
            setCompoundDrawablesRelative(glyph, null, null, null)
            compoundDrawablePadding = UiKit.dp(ctx, 5f)
        }
        setOnClickListener(click)
    }
}

internal class ActionPanel(private val ctx: Context) {
    private fun dp(n: Int) = UiKit.dp(ctx, n.toFloat())
    private fun color(id: Int) = UiKit.color(ctx, id)
    private val list = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(7), dp(6), dp(7), dp(6))
    }
    private lateinit var window: PopupWindow

    fun section(title: String) {
        if (list.childCount > 0) list.addView(View(ctx).apply {
            setBackgroundColor(color(R.color.bar_line))
        }, LinearLayout.LayoutParams(MATCH_PARENT, maxOf(1, dp(1))).apply {
            setMargins(dp(12), dp(6), dp(12), 0)
        })
        list.addView(TextView(ctx).apply {
            text = title
            textSize = 12f
            setTextColor(color(R.color.brand))
            setPadding(dp(12), dp(10), dp(12), dp(3))
            paint.isFakeBoldText = true
            isAccessibilityHeading = true
        })
    }

    fun item(label: String, icon: Int, detail: String = "", danger: Boolean = false,
             selected: Boolean = false, run: () -> Unit) {
        val tint = color(when {
            danger -> R.color.danger
            selected -> R.color.brand
            else -> R.color.icon
        })
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            minimumHeight = dp(if (detail.isEmpty()) 44 else 56)
            setPadding(dp(12), dp(5), dp(10), dp(5))
            contentDescription = if (detail.isBlank()) label else "$label，$detail"
            isSelected = selected
            background = UiKit.rippleRound(ctx, if (selected) color(R.color.tool_sel) else Color.TRANSPARENT, 12f)
            setOnClickListener { window.dismiss(); run() }
        }
        row.addView(ImageView(ctx).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(if (selected || danger) tint else color(R.color.icon_dim))
        }, LinearLayout.LayoutParams(dp(19), dp(19)).apply { marginEnd = dp(13) })
        val lines = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        lines.addView(TextView(ctx).apply {
            text = label
            textSize = 14.5f
            setTextColor(tint)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        if (detail.isNotEmpty()) lines.addView(TextView(ctx).apply {
            text = detail
            textSize = 12f
            setTextColor(color(R.color.icon_dim))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })
        row.addView(lines, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (selected) row.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_check)
            imageTintList = ColorStateList.valueOf(tint)
        }, dp(18), dp(18))
        list.addView(row, MATCH_PARENT, WRAP_CONTENT)
    }

    fun dismiss() = window.dismiss()

    fun content(view: View) {
        list.addView(view, MATCH_PARENT, WRAP_CONTENT)
    }

    fun show(anchor: View, avoid: Rect? = null, acceptsInput: Boolean = false, onDismiss: () -> Unit = {}): PopupWindow {
        val scroll = ScrollView(ctx).apply {
            background = UiKit.roundBg(color(R.color.bar), UiKit.dpF(ctx, 18f),
                color(R.color.bar_line), maxOf(1, dp(1)))
            clipToOutline = true
            addView(list)
        }
        val frame = Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
        val loc = IntArray(2).also { anchor.getLocationOnScreen(it) }
        val width = minOf(dp(306), (frame.width() - dp(20)).coerceAtLeast(dp(180)))
        val below = frame.bottom - loc[1] - anchor.height
        val above = loc[1] - frame.top
        val height = (maxOf(above, below) - dp(16)).coerceAtLeast(dp(96))
        scroll.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
        val x = (loc[0] + (anchor.width - width) / 2).coerceIn(frame.left + dp(8),
            maxOf(frame.left + dp(8), frame.right - width - dp(8)))
        window = PopupWindow(scroll, width, scroll.measuredHeight, true).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = UiKit.dpF(ctx, 12f)
            inputMethodMode = if (acceptsInput) PopupWindow.INPUT_METHOD_NEEDED else PopupWindow.INPUT_METHOD_NOT_NEEDED
            if (acceptsInput) softInputMode = android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            val previous = (anchor as? TextView)?.textColors
            if (anchor is TextView) anchor.setTextColor(color(R.color.brand))
            val close = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) { dismiss() }
            }
            anchor.addOnAttachStateChangeListener(close)
            setOnDismissListener {
                anchor.removeOnAttachStateChangeListener(close)
                if (acceptsInput && avoid != null) ViewCompat.setOnApplyWindowInsetsListener(anchor, null)
                if (anchor is TextView && previous != null) anchor.setTextColor(previous)
                onDismiss()
            }
            if (avoid == null) showAsDropDown(anchor, x - loc[0], dp(3))
            else {
                val gap = dp(22)
                val w = scroll.measuredWidth
                val h = scroll.measuredHeight
                val right = avoid.right + gap
                val left = avoid.left - gap - w
                val side = when {
                    right + w <= frame.right - dp(8) -> right
                    left >= frame.left + dp(8) -> left
                    else -> null
                }
                val py = when {
                    side != null -> avoid.centerY() - h / 2
                    avoid.top - frame.top >= h + gap || avoid.top - frame.top > frame.bottom - avoid.bottom ->
                        avoid.top - gap - h
                    else -> frame.bottom - h - dp(12)
                }.coerceIn(frame.top + dp(8), maxOf(frame.top + dp(8), frame.bottom - h - dp(8)))
                val win = IntArray(2).also { anchor.getLocationInWindow(it) }
                val px = (side ?: x) - loc[0] + win[0]
                val top = py - loc[1] + win[1]
                showAtLocation(anchor, Gravity.START or Gravity.TOP, px, top)
                if (acceptsInput) avoidKeyboard(anchor, px, top, frame.top + dp(8) - loc[1] + win[1])
            }
        }
        return window
    }
}

internal fun View.panel(items: ActionPanel.() -> Unit) = ActionPanel(context).apply(items).show(this)

internal fun PopupWindow.avoidKeyboard(anchor: View, x: Int, top: Int, minTop: Int) {
    val gap = UiKit.dp(anchor.context, 8f)
    val h = height
    ViewCompat.setOnApplyWindowInsetsListener(anchor) { view, insets ->
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
        val bottom = view.rootView.height - ime - gap
        val available = if (ime > 0) (bottom - minTop).coerceAtLeast(1) else h
        val newTop = if (ime > 0) minOf(top, bottom - h).coerceAtLeast(minTop) else top
        if (isShowing) update(x, newTop, width, minOf(h, available))
        insets
    }
    ViewCompat.requestApplyInsets(anchor)
}
