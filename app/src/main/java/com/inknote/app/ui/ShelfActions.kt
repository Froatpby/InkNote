package com.inknote.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.View
import android.widget.*
import com.inknote.app.R

/** Keep creation separate from search and from actions on selected documents. */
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
    private var sortLabel = ""
    private var createLabel = "新建笔记"
    private fun dp(n: Int) = UiKit.dp(context, n.toFloat())

    init {
        isFillViewport = true
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(UiKit.color(ctx, R.color.bar))
        val row = LinearLayout(ctx).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(3), dp(8), dp(9))
        }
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
        row.addView(Space(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        row.addView(sortButton)
        row.addView(viewButton)
        row.addView(choose)
        addView(row)
    }

    fun primary(title: String, action: () -> Unit) {
        createLabel = title
        newButton.contentDescription = title
        newButton.setOnClickListener { action() }
    }

    fun state(trash: Boolean, selecting: Boolean, list: Boolean, sort: String?) {
        visibility = if (selecting) GONE else VISIBLE
        tools.visibility = if (trash) GONE else VISIBLE
        sortButton.visibility = if (sort == null) GONE else VISIBLE
        sortLabel = sort.orEmpty()
        sortButton.contentDescription = "排序，当前$sortLabel"
        viewButton.setImageResource(if (list) R.drawable.ic_tiles else R.drawable.ic_list)
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val small = MeasureSpec.getSize(widthMeasureSpec) < dp(465)
        fun TextView.label(value: String) { if (text != value) text = value }
        newButton.label(if (small) "新建" else createLabel)
        sortButton.label(if (small) "排序" else "$sortLabel ▾")
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
