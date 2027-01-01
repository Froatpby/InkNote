package com.inknote.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.*
import com.inknote.app.R

internal fun shelfHeader(ctx: Context, heading: LinearLayout, search: View, actions: ShelfActions): LinearLayout =
    object : LinearLayout(ctx) {
        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            addView(heading, -1, -2)
            addView(actions, -1, -2)
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            search.layoutParams.width = (width - UiKit.dp(ctx, 172f)).coerceIn(UiKit.dp(ctx, 146f), UiKit.dp(ctx, 188f))
            val scaled = resources.configuration.fontScale.coerceAtLeast(1f)
            val inline = width >= UiKit.dp(ctx, 830f + 420f * (scaled - 1f))
            if (inline != (orientation == HORIZONTAL)) {
                orientation = if (inline) HORIZONTAL else VERTICAL
                heading.layoutParams = if (inline) LayoutParams(0, -2, 1f) else LayoutParams(-1, -2)
                actions.layoutParams = LayoutParams(if (inline) -2 else -1, -2)
                val pad = UiKit.dp(ctx, if (inline) 14f else 10f)
                heading.setPadding(UiKit.dp(ctx, 18f), pad, UiKit.dp(ctx, if (inline) 4f else 16f), pad)
                actions.inline(inline)
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

internal class ShelfActions(
    ctx: Context, notebook: () -> Unit, folder: () -> Unit, map: () -> Unit,
    markdown: () -> Unit, importFiles: (View) -> Unit, sort: (View) -> Unit,
    changeView: () -> Unit, select: () -> Unit
) : HorizontalScrollView(ctx) {
    private val create = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val tools = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val sortButton = ctx.command("排序", click = sort)
    private val viewButton = UiKit.iconBtn(ctx, R.drawable.ic_list, "切换网格和列表", 38f, 9f) { changeView() }
    private val choose = ctx.command("选择") { select() }
    private val newButton = ctx.command("新建笔记", R.drawable.ic_insert) { notebook() }
    private val importButton = ctx.command("导入", R.drawable.ic_download, importFiles)
    private val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val spacer = Space(ctx)
    private val rule = UiKit.dividerV(ctx, 21f).apply { visibility = GONE }
    private var inHeader = false
    private var sortLabel = ""
    private var createLabel = "新建笔记"
    private fun dp(n: Int) = UiKit.dp(context, n.toFloat())

    init {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(UiKit.color(ctx, R.color.bar))
        row.setPadding(dp(10), dp(3), dp(8), dp(9))
        val fill = UiKit.color(ctx, R.color.brand)
        val ink = UiKit.color(ctx, R.color.bar)
        create.background = UiKit.roundBg(fill, dp(22).toFloat())
        newButton.setTextColor(ink)
        newButton.compoundDrawableTintList = ColorStateList.valueOf(ink)
        newButton.setPadding(dp(12), 0, dp(8), 0)
        create.addView(newButton)
        create.addView(View(ctx).apply { setBackgroundColor(ink); alpha = .38f }, maxOf(1, dp(1)), dp(16))
        create.addView(UiKit.iconBtn(ctx, R.drawable.ic_down, "新建其他文档", 36f, 8f) { v ->
            v.panel {
                section("新建")
                item("笔记本", R.drawable.ic_book) { notebook() }
                item("文件夹", R.drawable.ic_folder) { folder() }
                item("思维导图", R.drawable.ic_map) { map() }
                item("Markdown 文档", R.drawable.ic_leaf) { markdown() }
            }
        }.apply { setColorFilter(ink) })
        tools.addView(create)
        tools.addView(importButton)
        row.addView(tools)
        row.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(sortButton)
        row.addView(viewButton)
        row.addView(choose)
        row.addView(rule)
        addView(row)
    }

    fun inline(enabled: Boolean) {
        inHeader = enabled
        row.setPadding(if (enabled) 0 else dp(10), if (enabled) 0 else dp(3),
            if (enabled) dp(20) else dp(8), if (enabled) 0 else dp(9))
        (create.layoutParams as LinearLayout.LayoutParams).marginStart = if (enabled) dp(6) else 0
        if (enabled) {
            tools.bringToFront()
            create.bringToFront()
        } else {
            listOf(spacer, sortButton, viewButton, choose, rule).forEach { it.bringToFront() }
            importButton.bringToFront()
        }
        rule.visibility = if (enabled && tools.visibility == VISIBLE) VISIBLE else GONE
        scrollTo(0, 0)
    }

    fun primary(title: String, action: () -> Unit) {
        createLabel = title
        newButton.contentDescription = title
        newButton.setOnClickListener { action() }
    }

    fun state(trash: Boolean, selecting: Boolean, list: Boolean, sort: String?) {
        visibility = if (selecting) GONE else VISIBLE
        tools.visibility = if (trash) GONE else VISIBLE
        rule.visibility = if (inHeader && !trash) VISIBLE else GONE
        sortButton.visibility = if (sort == null) GONE else VISIBLE
        sortLabel = sort.orEmpty()
        sortButton.contentDescription = "排序，当前$sortLabel"
        viewButton.setImageResource(if (list) R.drawable.ic_tiles else R.drawable.ic_list)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val small = !inHeader && MeasureSpec.getSize(widthMeasureSpec) < dp(465)
        fun TextView.label(value: String) { if (text != value) text = value }
        newButton.label(if (small) "新建" else createLabel)
        sortButton.label(if (small) "排序" else "$sortLabel ▾")
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
