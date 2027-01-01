package com.inknote.app.ui

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.*
import com.inknote.app.R

internal open class StyleSheet(protected val host: Activity, title: String) : Dialog(host) {
    protected fun dp(n: Int) = UiKit.dp(host, n.toFloat())
    protected val brand = Palette.current[R.color.brand]
    protected val border = Palette.current[R.color.bar_line]
    protected val dim = Palette.current[R.color.icon_dim]
    protected val panel = Palette.current[R.color.bar]
    protected fun row() = LinearLayout(host).apply { gravity = Gravity.CENTER_VERTICAL }
    protected fun column() = LinearLayout(host).apply { orientation = LinearLayout.VERTICAL }
    protected fun LinearLayout.add(view: View, w: Int = -1, h: Int = -2, weight: Float = 0f, gap: Int = 0) {
        addView(view, LinearLayout.LayoutParams(w, h, weight).apply { topMargin = dp(gap) })
    }
    protected fun label(value: String, size: Int = 14, bold: Boolean = false, ink: Int = Palette.current[R.color.icon]) =
        TextView(host).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(ink)
            paint.isFakeBoldText = bold
            gravity = Gravity.CENTER_VERTICAL
        }

    protected val body = column()
    protected val actions = row()
    protected val scroll = ScrollView(host)
    protected val header = row()
    protected val root: LinearLayout = object : LinearLayout(host) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val available = host.window.decorView.height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
            val limit = minOf(MeasureSpec.getSize(heightMeasureSpec), available - dp(48)).coerceAtLeast(dp(160))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST))
        }
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        root.orientation = LinearLayout.VERTICAL
        root.background = UiKit.roundBg(panel, dp(22).toFloat())
        root.setPadding(dp(18), dp(10), dp(18), dp(12))
        header.add(label(title, 19, true), 0, -2, 1f)
        header.add(host.command("取消") { dismiss() }.apply { setTextColor(dim) }, -2)
        root.add(header)
        scroll.addView(body)
        scroll.isVerticalScrollBarEnabled = false
        root.add(scroll, -1, -2, 1f, 6)
        root.add(View(host).apply { setBackgroundColor(border) }, -1, dp(1), gap = 12)
        root.add(actions, gap = 10)
        setContentView(root)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setDimAmount(.28f)
        setCanceledOnTouchOutside(true)
    }

    override fun onStart() {
        super.onStart()
        val width = host.window.decorView.width.takeIf { it > 0 } ?: host.resources.displayMetrics.widthPixels
        window?.setLayout(minOf(dp(484), width - dp(24)), -2)
    }

    protected fun confirm(text: String, action: () -> Unit) {
        actions.add(Space(host), 0, 1, 1f)
        actions.add(host.command(text) { action() }.apply {
            setTextColor(Color.WHITE)
            background = UiKit.rippleRound(host, brand, 18f)
            minWidth = dp(94)
        }, -2)
    }

    protected fun slider(title: String, range: IntRange, initial: Int, percent: Boolean = true, update: (Int) -> Unit): LinearLayout {
        fun amountText(n: Int) = if (percent) host.getString(R.string.style_percent, n) else n.toString()
        val value = label(amountText(initial), 13, true, brand).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        val bar = SeekBar(host).apply {
            contentDescription = title
            max = range.last - range.first
            progress = initial - range.first
            progressTintList = ColorStateList.valueOf(brand)
            thumbTintList = progressTintList
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(b: SeekBar) {}
                override fun onStopTrackingTouch(b: SeekBar) {}
                override fun onProgressChanged(b: SeekBar, p: Int, fromUser: Boolean) {
                    val amount = p + range.first
                    value.text = amountText(amount)
                    update(amount)
                }
            })
        }
        return row().apply {
            add(label(title), -2)
            add(bar, 0, dp(44), 1f)
            add(value, dp(46))
        }
    }

    protected fun swatches(title: String, colors: List<Int?>, selected: Int?, change: (Int?) -> Unit): LinearLayout {
        val line = row()
        var current = selected
        val choices = mutableListOf<Pair<Int?, View>>()
        fun pick(color: Int?) {
            current = color
            choices.forEach { (option, view) ->
                if (view is ColorDotView) view.isPicked = option == current
                else view.background = UiKit.roundBg(if (option == current) Palette.current[R.color.tool_sel] else Color.TRANSPARENT, dp(12).toFloat())
            }
            change(color)
        }
        colors.forEach { color ->
            val v = if (color == null) label("自动", 12, true, brand).apply {
                gravity = Gravity.CENTER
                if (current == null) background = UiKit.roundBg(Palette.current[R.color.tool_sel], dp(12).toFloat())
            } else ColorDotView(host, 34f).apply {
                dotColor = color
                isPicked = color == current
                contentDescription = title + (UiKit.PAPER_COLORS.firstOrNull { it.first == color }?.second ?: "#%06X".format(color and 0xffffff))
            }
            v.setOnClickListener { pick(color) }
            choices.add(color to v)
            line.add(v, 0, dp(42), 1f)
        }
        val more = host.command("调色") {
            InkColors.show(host, current ?: 0xff9faabd.toInt(), null, opaque = true) { pick(it) }
        }.apply {
            contentDescription = "自定义$title"
            setTextColor(brand)
            background = UiKit.rippleRound(host, Palette.current[R.color.tool_sel], 14f)
        }
        line.add(more, -2, dp(38))
        return line
    }
}

internal class ThemeEditor(host: Activity) : StyleSheet(host, "自定义主题") {
    private var tints = ThemeTints.saved()

    fun open(done: () -> Unit) {
        actions.add(host.command("恢复默认") { tints = ThemeTints(); render() }, -2)
        confirm("应用主题") {
            tints.save()
            Palette.choose(Palette.custom(tints))
            dismiss()
            done()
        }
        render()
        show()
    }

    private fun render() {
        body.removeAllViews()
        val scene = FrameLayout(host)
        val example = row()
        fun preview() {
            val theme = Palette.custom(tints)
            scene.removeAllViews()
            scene.addView(PaletteScene(host, theme))
            example.background = UiKit.roundBg(theme[R.color.desk], dp(12).toFloat())
            example.removeAllViews()
            example.add(label("我的笔记", 15, true, theme[R.color.icon]), 0, -2, 1f)
            example.add(label("新建笔记", 13, true, Color.WHITE).apply {
                gravity = Gravity.CENTER
                background = UiKit.roundBg(theme[R.color.brand], dp(16).toFloat())
            }, dp(92), dp(34))
        }
        example.setPadding(dp(14), 0, dp(10), 0)
        body.add(scene, -1, dp(106))
        body.add(example, -1, dp(54), gap = 6)
        preview()
        fun colors(vararg hex: String) = hex.map { Color.parseColor("#$it") }
        body.add(label("主题色", 14, true), gap = 16)
        body.add(swatches("主题色", colors("126D68","3F629F","804D94","9D435F","A35A24","50673E"), tints.accent) {
            tints = tints.copy(accent = it!!)
            preview()
        }, gap = 4)
        body.add(label("背景色调", 14, true), gap = 12)
        body.add(swatches("背景色调", colors("90CABE","90B6E0","B8A5DB","E7AFA6","E9C07C","ABB5BB"), tints.surface) {
            tints = tints.copy(surface = it!!)
            preview()
        }, gap = 4)
        body.add(slider("背景浓度", 5..35, tints.strength) {
            tints = tints.copy(strength = it)
            preview()
        }, gap = 6)
        body.add(label("浅色会自动加深以保证文字清晰。纸张和墨迹颜色保持原样。", 12, false, dim))
    }
}
