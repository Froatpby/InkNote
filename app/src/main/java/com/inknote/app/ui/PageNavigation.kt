package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.InsetDrawable
import android.text.InputType
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.R
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.model.LayoutMode

internal class PageNavigator(
    private val ctx: Context,
    private val canvas: () -> InkCanvasView,
    overview: () -> Unit,
    jump: () -> Unit,
    toggle: () -> Unit,
    nameBookmark: () -> Unit
) {
    private fun dp(n: Int) = UiKit.dp(ctx, n.toFloat())
    private val brand = UiKit.color(ctx, R.color.brand)
    private var dim = UiKit.color(ctx, R.color.icon_dim)
    private val bookmark = UiKit.iconBtn(ctx, R.drawable.ic_mark, "书签标记（长按命名）", 38f, 9f) { toggle() }
    private val grid = UiKit.iconBtn(ctx, R.drawable.ic_page_grid, "页面管理（长按跳转页码）", 38f, 9f) { overview() }
    private val number = object : androidx.appcompat.widget.AppCompatTextView(ctx) {
        private var down = 0f
        private var swiping = false
        override fun performClick() = super.performClick()
        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    down = event.x
                    swiping = false
                }
                MotionEvent.ACTION_MOVE -> if (!swiping && kotlin.math.abs(event.x - down) >= dp(14)) {
                    swiping = true
                    val cancel = MotionEvent.obtain(event)
                    cancel.action = MotionEvent.ACTION_CANCEL
                    super.onTouchEvent(cancel)
                    cancel.recycle()
                }
                MotionEvent.ACTION_UP -> if (swiping) {
                    if (event.x - down >= dp(24)) canvas().prevPage()
                    if (down - event.x >= dp(24)) canvas().nextPage()
                    return true
                }
            }
            return swiping || super.onTouchEvent(event)
        }
    }.apply {
        isSingleLine = true
        includeFontPadding = false
        gravity = Gravity.CENTER
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        fontFeatureSettings = "tnum"
        setTextColor(brand)
        androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 10, 14, 1, TypedValue.COMPLEX_UNIT_SP)
        setPadding(dp(12), 0, dp(12), 0)
        background = UiKit.rippleRound(ctx, android.graphics.Color.TRANSPARENT, 18f)
        compoundDrawablePadding = dp(4)
        tooltipText = "点按打开页面总览，左右滑动翻页，长按跳转页码"
        setOnClickListener { overview() }
        setOnLongClickListener { jump(); true }
    }

    val view = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        setPadding(dp(1), dp(1), dp(1), dp(1))
        background = UiKit.roundBg(UiKit.color(ctx, R.color.bar), dp(22).toFloat(),
            UiKit.color(ctx, R.color.bar_line), dp(1))
        elevation = dp(2).toFloat()
        bookmark.setOnLongClickListener { nameBookmark(); true }
        grid.setOnLongClickListener { jump(); true }
        grid.imageTintList = ColorStateList.valueOf(brand)
        addView(bookmark)
        addView(number, LinearLayout.LayoutParams(-2, dp(38)))
        addView(grid)
    }

    fun update(range: String, total: Int) {
        val many = total > 1
        bookmark.visibility = if (many) View.GONE else View.VISIBLE
        grid.visibility = bookmark.visibility
        number.visibility = if (many) View.VISIBLE else View.GONE
        if (!many) return
        val secondary = UiKit.color(ctx, R.color.icon_dim)
        if (number.text.toString() != range || dim != secondary) {
            dim = secondary
            val split = range.indexOf('/')
            val digits = total.toString().length
            val spread = canvas().layoutMode == LayoutMode.HORIZONTAL_DOUBLE
            number.minWidth = dp(42 + digits * 16 + if (spread) 6 + digits * 8 else 0)
            number.text = SpannableString(range).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, split, 0)
                setSpan(ForegroundColorSpan(dim), split, length, 0)
            }
            number.contentDescription = "页面总览，当前 $range，长按跳转页码"
        }
    }

    fun setBookmarked(on: Boolean) {
        if (bookmark.isSelected == on) return
        val marker = if (on) AppCompatResources.getDrawable(ctx, R.drawable.ic_bookmark_filled)?.mutate()?.apply {
            setTint(UiKit.color(ctx, R.color.danger))
            setBounds(0, 0, dp(14), dp(14))
        } else null
        number.setCompoundDrawablesRelative(marker, null, null, null)
        bookmark.isSelected = on
        bookmark.setImageResource(if (on) R.drawable.ic_bookmark_filled else R.drawable.ic_mark)
        bookmark.imageTintList = ColorStateList.valueOf(UiKit.color(ctx, if (on) R.color.danger else R.color.icon))
    }
}

internal class PageJumpControls(ctx: Context, private val jump: (Int) -> Unit) : LinearLayout(ctx) {
    private fun dp(n: Int) = UiKit.dp(context, n.toFloat())
    private val brand = UiKit.color(ctx, R.color.brand)
    private var count = 0
    private val field = EditText(ctx).apply {
        contentDescription = "目标页码"
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_NUMBER
        imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        setSelectAllOnFocus(true)
        gravity = Gravity.CENTER
        textSize = 15f
        paint.isFakeBoldText = true
        fontFeatureSettings = "tnum"
        setTextColor(brand)
        highlightColor = (brand and 0x00ffffff) or 0x33000000
        setPadding(dp(4), 0, dp(4), 0)
        background = UiKit.roundBg(UiKit.color(ctx, R.color.tool_sel), dp(12).toFloat())
        setOnEditorActionListener { _, action, event ->
            when {
                action == EditorInfo.IME_ACTION_GO || action == EditorInfo.IME_ACTION_DONE -> {
                    submit()
                    true
                }
                event?.keyCode == KeyEvent.KEYCODE_ENTER || event?.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (event.action == KeyEvent.ACTION_UP) submit()
                    true
                }
                else -> false
            }
        }
    }
    private val totalLabel = TextView(ctx).apply {
        textSize = 14f
        setTextColor(UiKit.color(ctx, R.color.icon_dim))
        isSingleLine = true
    }
    private val track = SeekBar(ctx).apply {
        contentDescription = "滑动选择页码"
        progressTintList = ColorStateList.valueOf(brand)
        thumbTintList = progressTintList
        progressBackgroundTintList = ColorStateList.valueOf(UiKit.color(ctx, R.color.bar_line))
        setPadding(dp(12), 0, dp(12), 0)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) {
                    field.setText(ctx.getString(R.string.page_picker_number, value + 1))
                    field.selectAll()
                }
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        addView(track, LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(6) })
        addView(field, LayoutParams(dp(58), dp(38)))
        addView(totalLabel, LayoutParams(-2, -2))
        field.doAfterTextChanged {
            val n = it.toString().toIntOrNull()
            if (n != null && n in 1..count) track.progress = n - 1
        }
    }

    fun bind(total: Int, index: Int) {
        count = total
        track.max = (total - 1).coerceAtLeast(0)
        totalLabel.text = context.getString(R.string.page_picker_total, total)
        field.error = null
        field.setText(context.getString(R.string.page_picker_number, (index + 1).coerceIn(1, maxOf(total, 1))))
        field.selectAll()
    }

    fun focusInput() {
        field.requestFocus()
        field.selectAll()
    }

    fun submit(number: Int? = field.text.toString().toIntOrNull()) {
        if (number == null || number !in 1..count) {
            focusInput()
            field.error = "请输入 1 到 $count 之间的页码"
            return
        }
        jump(number - 1)
    }
}

internal fun Activity.showPagePicker(canvas: InkCanvasView, total: Int, jump: (Int) -> Unit,
                                     overview: (() -> Unit)?, bookmark: (() -> Unit)?, nameBookmark: (() -> Unit)?) {
    fun dp(n: Int) = UiKit.dp(this, n.toFloat())
    val brand = UiKit.color(this, R.color.brand)
    val textColor = UiKit.color(this, R.color.icon)
    val surface = UiKit.color(this, R.color.bar)
    val ctx = this
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(12), dp(16), 0)
    }
    val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    header.addView(TextView(this).apply {
        text = "跳转页码"
        textSize = 16f
        paint.isFakeBoldText = true
        setTextColor(textColor)
    }, LinearLayout.LayoutParams(0, -2, 1f))
    lateinit var dialog: AlertDialog
    if (bookmark != null) {
        val marked = canvas.notebook?.pages?.getOrNull(canvas.currentPageIndex())?.bookmarked == true
        val button = UiKit.iconBtn(ctx, if (marked) R.drawable.ic_bookmark_filled else R.drawable.ic_mark,
            if (marked) "取消书签" else "添加书签", 40f, 9f) {
            dialog.dismiss()
            bookmark()
        }
        if (marked) button.imageTintList = ColorStateList.valueOf(UiKit.color(ctx, R.color.danger))
        if (nameBookmark != null) button.setOnLongClickListener {
            dialog.dismiss()
            nameBookmark()
            true
        }
        header.addView(button)
    }
    if (overview != null) header.addView(UiKit.iconBtn(ctx, R.drawable.ic_page_grid, "页面总览", 40f, 9f) {
        dialog.dismiss()
        overview()
    })
    box.addView(header, -1, -2)
    val controls = PageJumpControls(this) { index ->
        jump(index)
        dialog.dismiss()
    }
    controls.bind(total, canvas.currentPageIndex())
    box.addView(controls, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0,dp(6),0,dp(10)) })
    val quick = LinearLayout(this)
    box.addView(quick, -1, -2)
    dialog = AlertDialog.Builder(this)
        .setView(box)
        .setPositiveButton("跳转", null)
        .setNegativeButton("取消", null)
        .create()
    fun shortcut(label: String, enabled: Boolean = true, run: () -> Unit) {
        val button = UiKit.pillText(this, label) { run() }.apply {
            isEnabled = enabled
            alpha = if (enabled) 1f else .4f
            isSingleLine = true
            setPadding(dp(2), 0, dp(2), 0)
            setAutoSizeTextTypeUniformWithConfiguration(9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
            background = UiKit.rippleRound(ctx, UiKit.color(ctx, R.color.desk), 10f)
        }
        quick.addView(button, LinearLayout.LayoutParams(0, dp(36), 1f).apply {
            if (quick.childCount > 0) marginStart = dp(5)
        })
    }
    shortcut("首页 (1)") { controls.submit(1) }
    shortcut("上一页", canvas.hasPrevPage()) { canvas.prevPage(false); dialog.dismiss() }
    shortcut("下一页", canvas.hasNextPage()) { canvas.nextPage(false); dialog.dismiss() }
    shortcut("末页 ($total)") { controls.submit(total) }
    dialog.window?.apply {
        setBackgroundDrawable(UiKit.roundBg(surface, dp(22).toFloat()))
        setGravity(Gravity.BOTTOM or Gravity.END)
        setDimAmount(0f)
        attributes = attributes.apply { x = dp(14); y = dp(14) }
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
    }
    dialog.show()
    dialog.window?.setLayout(minOf(dp(332), window.decorView.width - dp(32)).coerceAtLeast(dp(200)), -2)
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setTextColor(UiKit.color(this, R.color.icon_dim))
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
        backgroundTintList = null
        background = InsetDrawable(UiKit.rippleRound(ctx, brand, 18f), dp(3), dp(5), dp(3), dp(5))
        setTextColor(surface)
        minWidth = dp(88)
        minHeight = dp(48)
        setPadding(dp(16), 0, dp(16), 0)
        stateListAnimator = null
        setOnClickListener { controls.submit() }
    }
    (dialog.getButton(AlertDialog.BUTTON_POSITIVE).parent as? ViewGroup)?.apply {
        setPadding(dp(16), dp(8), dp(16), dp(10))
    }
    controls.focusInput()
}
