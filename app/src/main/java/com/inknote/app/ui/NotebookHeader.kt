package com.inknote.app.ui

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.*
import com.inknote.app.R

internal enum class NotebookMenu(val label: String) {
    FILE("文件"), INSERT("插入"), PAGE("页面"), READ("阅读"), STUDY("学习"), SETTINGS("设置")
}

/** A narrow window gets a second row. Only redundant shortcuts can disappear. */
internal class NotebookHeader(
    ctx: Context,
    back: () -> Unit,
    open: () -> Unit,
    rename: () -> Unit,
    sync: () -> Unit,
    menu: (NotebookMenu, View) -> Unit,
    split: (View) -> Unit,
    crop: () -> Unit,
    bookmark: () -> Unit,
    nameBookmark: () -> Unit,
    pages: () -> Unit,
    add: () -> Unit,
    focus: () -> Unit,
    paper: () -> Unit,
    margin: () -> Unit,
) : LinearLayout(ctx) {
    private fun dp(v: Int) = UiKit.dp(context, v.toFloat())
    private val identity = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val actions = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val track = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(actions)
    }
    private val study = ctx.command("学习") { menu(NotebookMenu.STUDY, it) }
    private val splitButton = ctx.command("分屏", R.drawable.ic_split, split)
    private val clip = ctx.command("摘录", R.drawable.ic_crop) { crop() }
    private val templates = ctx.command("纸张") { paper() }
    private val margins = ctx.command("留白") { margin() }
    val title = ctx.command("") { rename() }.apply {
        textSize = 16f
        paint.isFakeBoldText = true
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        ellipsize = TextUtils.TruncateAt.END
        tooltipText = "重命名笔记"
    }
    val status = ctx.command("待同步", R.drawable.ic_sync) { sync() }.apply {
        textSize = 11.5f
        setTextColor(UiKit.color(ctx, R.color.icon_dim))
        setPadding(dp(4), 0, dp(4), 0)
        contentDescription = "编辑时同步设置"
        visibility = GONE
    }
    private fun icon(id: Int, desc: String, click: () -> Unit) =
        UiKit.iconBtn(context, id, desc, 40f, 10f) { click() }
    val mark = icon(R.drawable.ic_mark, "书签标记（长按命名）", bookmark).apply {
        setOnLongClickListener { nameBookmark(); true }
    }
    private val grid = icon(R.drawable.ic_tiles, "页面与书签管理", pages)
    private val plus = icon(R.drawable.ic_add_sheet, "新增一页", add)
    private val fullscreen = icon(R.drawable.ic_focus, "全屏专注模式", focus)
    private var infinite = false
    private var pdf = false
    private var splitVisible = false
    private var cropping = false

    init {
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(UiKit.color(ctx, R.color.bar))
        setPadding(dp(5), dp(3), dp(6), dp(3))
        identity.addView(icon(R.drawable.ic_back, "返回书架", back))
        identity.addView(title, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        identity.addView(icon(R.drawable.ic_insert, "新建或打开标签页", open))
        identity.addView(Space(ctx), LayoutParams(0, 1, 1f))
        identity.addView(status)
        addView(identity, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        for (group in NotebookMenu.entries) {
            if (group == NotebookMenu.SETTINGS) continue
            val entry = if (group == NotebookMenu.STUDY) study else ctx.command(group.label) { menu(group, it) }
            entry.setPadding(dp(8), 0, dp(8), 0)
            actions.addView(entry)
        }
        actions.addView(UiKit.dividerV(ctx, 18f))
        listOf(splitButton, clip, templates, margins, mark, grid, plus, fullscreen).forEach(actions::addView)
        actions.addView(UiKit.iconBtn(ctx, R.drawable.ic_tune, "书写设置", 40f, 10f) {
            menu(NotebookMenu.SETTINGS, it)
        })
        addView(track)
    }

    fun document(isInfinite: Boolean, isPdf: Boolean) {
        infinite = isInfinite
        pdf = isPdf
        study.visibility = if (infinite) GONE else VISIBLE
        requestLayout()
    }

    private fun toggle(button: TextView, active: Boolean) {
        button.isSelected = active
        button.setTextColor(UiKit.color(context, if (active) R.color.brand else R.color.icon))
        button.compoundDrawables.filterNotNull().forEach { it.setTint(button.currentTextColor) }
        button.background = UiKit.rippleRound(context,
            if (active) UiKit.color(context, R.color.tool_sel) else Color.TRANSPARENT, 22f)
    }

    fun updateSplit(on: Boolean) {
        splitVisible = on
        toggle(splitButton, on)
        requestLayout()
    }

    fun updateCrop(on: Boolean) {
        cropping = on
        toggle(clip, on)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        // Reserve room for the document name, even at large system font sizes.
        val optional = listOf(clip, templates, margins, mark, grid, plus, fullscreen)
        fun natural(view: View): Int {
            view.measure(free, free)
            val lp = view.layoutParams as? MarginLayoutParams
            val measured = lp?.width?.takeIf { it > 0 } ?: view.measuredWidth
            return measured + (lp?.marginStart ?: 0) + (lp?.marginEnd ?: 0)
        }
        val textPad = dp(when {
            width < dp(335) -> 4
            width < dp(352) -> 6
            else -> 8
        })
        val splitPad = if (width < dp(335)) textPad else dp(10)
        splitButton.setPadding(splitPad, 0, splitPad, 0)
        for (i in 0 until NotebookMenu.entries.size - 1) actions.getChildAt(i).setPadding(textPad, 0, textPad, 0)
        val fixed = (0 until actions.childCount).map { actions.getChildAt(it) }
            .filter { it !in optional && it.visibility == VISIBLE }.sumOf(::natural)
        val base = dp(92) + if (status.visibility == VISIBLE) natural(status) else 0
        val reserved = dp(154) + base
        val twoRows = width < fixed + reserved
        val direction = if (twoRows) VERTICAL else HORIZONTAL
        if (direction != orientation) orientation = direction
        (identity.layoutParams as LayoutParams).apply {
            this.width = if (twoRows) LayoutParams.MATCH_PARENT else 0
            weight = if (twoRows) 0f else 1f
        }
        var budget = width - fixed - if (twoRows) 0 else reserved
        fun allow(button: View, available: Boolean) {
            val cost = natural(button)
            val fits = available && budget >= cost
            button.visibility = if (fits) VISIBLE else GONE
            if (fits) budget -= cost
        }
        allow(clip, pdf || splitVisible || cropping)
        allow(grid, !infinite)
        allow(margins, pdf && !infinite)
        allow(plus, !infinite)
        allow(mark, !infinite)
        allow(templates, !pdf)
        allow(fullscreen, true)
        val maxTitle = (if (twoRows) width - base else reserved + budget - base).coerceIn(dp(40), dp(320))
        if (title.maxWidth != maxTitle) title.maxWidth = maxTitle
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
