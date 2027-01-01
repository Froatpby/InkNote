package com.inknote.app.ui

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.*
import android.widget.LinearLayout.LayoutParams as Box
import androidx.appcompat.widget.SwitchCompat
import com.inknote.app.R
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.OverlayView
import com.inknote.app.ink.PenFeel
import com.inknote.app.ink.tool
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import com.inknote.app.model.StrokeKind
import com.inknote.app.model.Template

@SuppressLint("ClickableViewAccessibility")
internal class PenFeelDialog(
    private val host: AppearanceActivity,
    private var kind: StrokeKind = StrokeKind.PEN,
) : Dialog(host) {
    private val drafts = StrokeKind.entries.associateWith(PenFeel::load).toMutableMap()
    private val profile get() = drafts.getValue(kind)
    private val kinds = listOf(StrokeKind.PEN, StrokeKind.PENCIL, StrokeKind.BALLPOINT, StrokeKind.HIGHLIGHTER,
        StrokeKind.BRUSH, StrokeKind.CHISEL, StrokeKind.DASHED)
    private val brand = Palette.current[R.color.brand]
    private val bar = Palette.current[R.color.bar]
    private val tone = Palette.current[R.color.icon]
    private val dim = Palette.current[R.color.icon_dim]
    private val line = Palette.current[R.color.bar_line]
    private fun dp(n: Int) = UiKit.dp(context, n.toFloat())
    private fun group(column: Boolean = false) = LinearLayout(context).apply {
        orientation = if (column) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (!column) gravity = Gravity.CENTER_VERTICAL
    }
    private fun label(s: String, sp: Int = 14, color: Int = tone, bold: Boolean = false) =
        TextView(context).apply {
            text = s
            textSize = sp.toFloat()
            setTextColor(color)
            paint.isFakeBoldText = bold
            gravity = Gravity.CENTER_VERTICAL
            includeFontPadding = false
        }

    private val root = group(true)
    private val choices = group(true)
    private val form = group(true)
    private val scroll = ScrollView(context).apply {
        scrollBarStyle = View.SCROLLBARS_OUTSIDE_INSET
        addView(form)
    }
    private val curve = PenFeelPreview(context)
    private val example = PenFeelPreview(context, sample = true)
    private var chartRoom = false
    private val chartTitle = group()
    private val widthLabel = label("", 12, dim)
    private val trial = InkCanvasView(context)
    private val pad = FrameLayout(context)
    private val preview = group(true)
    private val body = group()
    private val heading = group()
    private val undo = UiKit.iconBtn(context, R.drawable.ic_undo, "撤销试写", 38f, 9f) { trial.undoAction() }
    private var lastWidth = 0
    private var lastHeight = 0
    private val resize = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
        if (r-l != or-ol || b-t != ob-ot) fit()
    }

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        window?.setDimAmount(.30f)
        setCanceledOnTouchOutside(true)
        root.background = UiKit.roundBg(bar, dp(22).toFloat())
        root.clipToOutline = true
        setContentView(root)
        heading.addView(label("压感与笔触", 20, tone, true), Box(0, -1, 1f))
        heading.addView(context.command("取消") { cancel() })
        heading.addView(context.command("保存") {
            PenFeel.save(drafts.values)
            dismiss()
        }.apply {
            background = UiKit.rippleRound(context, brand, 19f)
            setTextColor(bar)
        }, Box(dp(70), dp(38)))
        root.addView(heading, Box(-1, dp(64)))
        root.addView(choices)
        root.addView(body, Box(-1, 0, 1f).apply { topMargin = dp(12) })

        chartTitle.addView(label("压感曲线", 14, tone, true), Box(0, -1, 1f))
        chartTitle.addView(widthLabel)
        preview.addView(chartTitle, Box(-1, dp(32)))
        curve.background = UiKit.roundBg(Palette.current[R.color.desk], dp(12).toFloat())
        curve.contentDescription = "横轴为笔压，纵轴为笔画粗细"
        preview.addView(curve, Box(-1, dp(130)))

        val trialTitle = group()
        trialTitle.addView(label("试写", 14, tone, true))
        trialTitle.addView(label("   不会保存到笔记", 12, dim), Box(0, -1, 1f))
        trialTitle.addView(undo)
        trialTitle.addView(context.command("清空") {
            trial.clearPage(0)
            trial.zoomToFit()
        })
        preview.addView(trialTitle, Box(-1, dp(48)))
        pad.background = UiKit.roundBg(line, dp(14).toFloat())
        pad.clipToOutline = true
        val inside = FrameLayout(context).apply {
            background = UiKit.roundBg(bar, dp(13).toFloat())
            clipToOutline = true
        }
        pad.addView(inside, FrameLayout.LayoutParams(-1, -1).apply { setMargins(1, 1, 1, 1) })
        preview.addView(pad, Box(-1, 0, 1f))
        val overlay = OverlayView(context)
        inside.addView(trial)
        inside.addView(example)
        inside.addView(overlay)
        trial.overlay = overlay
        trial.stylusOnlyOverride = false
        val sheet = Page(template = Template.DOTTED, isInfinite = true)
        trial.setDocument(Notebook("pen-trial", "试写", arrayListOf(sheet)), context.cacheDir, null)
        EditorActivity.trialWidths(host).copyInto(trial.strokeWidth)
        fun refreshTrial() {
            example.visibility = if (sheet.items.isEmpty()) View.VISIBLE else View.GONE
            undo.isEnabled = trial.undo.canUndo
            undo.alpha = if (undo.isEnabled) 1f else .35f
        }
        trial.listener = object : InkCanvasView.Listener {
            override fun onContentChanged() = refreshTrial()
        }
        trial.setOnTouchListener { _, event ->
            curve.observe(event)
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> example.visibility = View.GONE
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                    trial.post { refreshTrial() }
            }
            false
        }
        refreshTrial()
        render()
    }

    override fun onStart() {
        super.onStart()
        host.window.decorView.addOnLayoutChangeListener(resize)
        fit()
    }

    override fun onStop() {
        host.window.decorView.removeOnLayoutChangeListener(resize)
        super.onStop()
    }

    private fun fit() {
        val cfg = host.resources.configuration
        val view = host.window.decorView
        val w = minOf(dp(cfg.screenWidthDp), view.width.takeIf { it > 0 } ?: Int.MAX_VALUE)
        val h = minOf(dp(cfg.screenHeightDp), view.height.takeIf { it > 0 } ?: Int.MAX_VALUE)
        if (lastWidth == w && lastHeight == h) return
        lastWidth = w
        lastHeight = h
        val wide = w >= dp(700)
        val width = minOf(dp(896), w - dp(if (wide) 32 else 12))
        val height = minOf(dp(664), h - dp(if (h > dp(700)) 48 else 16))
        window?.setLayout(width, height)
        val gutter = dp(if (wide) 24 else 14)
        root.setPadding(gutter, 0, gutter, gutter)
        val narrow = width - 2 * gutter < dp(56 * kinds.size) * cfg.fontScale
        choices.removeAllViews()
        for (row in kinds.chunked(if (narrow) 4 else kinds.size)) {
            val rowIndex = choices.childCount
            val tabs = context.settingChoices(row.map { it.label }, row.indexOf(kind)) { index ->
                for (i in 0 until choices.childCount) {
                    if (i != rowIndex) (choices.getChildAt(i) as RadioGroup).clearCheck()
                }
                kind = row[index]
                render()
            }
            choices.addView(tabs, Box(-1, -2).apply { if (choices.childCount > 0) topMargin = dp(4) })
        }
        body.removeAllViews()
        body.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        chartRoom = wide && height >= dp(490)
        updateChart(profile)
        if (wide) {
            body.addView(scroll, Box(0, -1, 1.1f).apply { marginEnd = dp(24) })
            body.addView(preview, Box(0, -1, 1f))
        } else {
            body.addView(preview, Box(-1, minOf(dp(218), height / 3)))
            body.addView(scroll, Box(-1, 0, 1f))
        }
    }

    private fun update(value: PenFeel) {
        drafts[kind] = value
        trial.trialPen = value
        example.profile = value
        updateChart(value)
    }

    private fun updateChart(value: PenFeel) {
        val visible = chartRoom && kind.pressureSensitive && value.pressure
        curve.visibility = if (visible) View.VISIBLE else View.GONE
        chartTitle.visibility = curve.visibility
        if (visible) {
            curve.profile = value
            widthLabel.text = context.getString(R.string.ink_pen_range, value.light, value.heavy)
        }
    }

    private fun render() {
        val p = profile
        trial.tool = kind.tool
        update(p)
        form.removeAllViews()
        scroll.scrollTo(0, 0)
        val head = group()
        val title = when (kind) {
            StrokeKind.CHISEL -> "斜面笔尖"
            StrokeKind.DASHED -> "虚线笔触"
            else -> if (kind.pressureSensitive) "手写笔压感" else "等宽笔触"
        }
        head.addView(label(title, 15, brand, true),
            Box(0, -1, 1f))
        if (kind.pressureSensitive) {
            val toggle = SwitchCompat(context).apply {
                showText = false
                contentDescription = "手写笔压感"
                isChecked = p.pressure
                val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                thumbTintList = ColorStateList(states, intArrayOf(brand, dim))
                trackTintList = ColorStateList(states, intArrayOf((brand and 0xffffff) or 0x55000000, line))
                setOnCheckedChangeListener { _, enabled ->
                    update(profile.copy(pressure = enabled))
                    render()
                }
            }
            head.addView(toggle)
        }
        head.addView(context.command("恢复默认") {
            update(PenFeel(kind))
            render()
        }.apply { setTextColor(dim); textSize = 13f; tooltipText = "仅恢复这支笔" },
            Box(-2, -1).apply { marginStart = dp(12) })
        form.addView(head, Box(-1, dp(42)))
        if (kind.pressureSensitive && p.pressure) {
            hint("灵敏度越高，轻压越容易写粗。粗细按当前笔宽计算。")
            slider("灵敏度", p.sensitivity) { update(profile.copy(sensitivity = it)) }
            lateinit var heavy: SeekBar
            val light = slider("最细", p.light, PenFeel.minimum(kind), 99) {
                update(profile.copy(light = it, heavy = maxOf(profile.heavy, it + 1)))
                heavy.progress = profile.heavy
            }
            heavy = slider("最粗", p.heavy, PenFeel.minimum(kind) + 1) {
                update(profile.copy(heavy = it, light = minOf(profile.light, it - 1)))
                light.progress = profile.light
            }
        } else {
            hint(when (kind) {
                StrokeKind.CHISEL -> "粗细随行笔方向变化，与笔压无关。试着连写几个横竖折角。"
                StrokeKind.DASHED -> "沿笔迹等距画出虚线。调粗笔画，线段和间隔会随之变长。"
                else -> if (kind.pressureSensitive) "手写笔用力大小不再改变线宽，仍可调整笔锋。"
                    else "线宽固定，手写笔和手指可以分别调节防抖。"
            })
        }
        slider("手写笔防抖", p.penSmooth) { update(profile.copy(penSmooth = it)) }
        if (kind.pressureSensitive) {
            section("笔锋", "数值越高，笔尖越细。最左端为自动。")
            slider("起笔", p.tip.start, -1) { update(profile.copy(tip = profile.tip.copy(start = it))) }
            slider("收笔", p.tip.end, -1) { update(profile.copy(tip = profile.tip.copy(end = it))) }
        }
        section("手指与电容笔", if (kind.pressureSensitive) "按书写速度模拟粗细变化。" else "")
        slider("触控防抖", p.touchSmooth) { update(profile.copy(touchSmooth = it)) }
        if (kind.pressureSensitive) {
            slider("快写变细", p.speed) { update(profile.copy(speed = it)) }
        }
    }

    private fun hint(s: String) {
        form.addView(label(s, 12, dim).apply { setPadding(0, dp(2), 0, dp(5)) })
    }

    private fun section(title: String, help: String) {
        form.addView(View(context).apply { setBackgroundColor(line) }, Box(-1, 1).apply {
            topMargin = dp(7)
            bottomMargin = dp(10)
        })
        val header = group()
        header.addView(label(title, 15, brand, true))
        if (help.isNotEmpty()) header.addView(label(help, 12, dim), Box(0, -2, 1f).apply { marginStart = dp(12) })
        form.addView(header)
    }

    private fun slider(title: String, value: Int, low: Int = 0, high: Int = 100, change: (Int) -> Unit): SeekBar {
        fun display(v: Int) = when {
            v < 0 -> "自动"
            v == 0 && low == 0 && title != "灵敏度" -> "关闭"
            else -> "$v%"
        }
        val row = group()
        val number = label(display(value), 13, brand, true).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        row.addView(label(title), Box(dp(82), -1))
        val slider = SeekBar(context).apply {
            contentDescription = title
            min = low
            max = high
            progress = value
            progressTintList = ColorStateList.valueOf(brand)
            progressBackgroundTintList = ColorStateList.valueOf(dim)
            thumbTintList = ColorStateList.valueOf(brand)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar, v: Int, fromUser: Boolean) {
                    number.text = display(v)
                    if (fromUser) change(v)
                }
                override fun onStartTrackingTouch(bar: SeekBar) {}
                override fun onStopTrackingTouch(bar: SeekBar) {}
            })
        }
        row.addView(slider, Box(0, -1, 1f))
        row.addView(number, Box(dp(43), -1))
        form.addView(row, Box(-1, dp(42)))
        return slider
    }
}
