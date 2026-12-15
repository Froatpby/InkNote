package com.inknote.app.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.*
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.inknote.app.App
import com.inknote.app.R
import com.inknote.app.data.Exporter
import com.inknote.app.ink.PdfPages
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class PageOverviewDialog(
    private val ctx: Context,
    private val notebook: Notebook,
    private val dir: File,
    private val pdf: PdfPages?,
    private val currentIndexProvider: () -> Int,
    private val callbacks: Callbacks,
) : Dialog(ctx) {

    interface Callbacks {
        fun onJumpToPage(index: Int)
        fun onAddPageAfter(index: Int)
        fun onDuplicatePage(index: Int)
        fun onDeletePage(index: Int)
        fun onMovePage(from: Int, to: Int)
        fun onStylePage(index: Int)
        fun onMarginPage(index: Int)
        fun onToggleBookmark(index: Int)
        fun onExportPagePng(index: Int)
    }

    private val thumbExec = Executors.newSingleThreadExecutor()
    private val thumbCache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val pendingThumbs = HashSet<String>()
    private lateinit var titleView: TextView
    private lateinit var tabAll: TextView
    private lateinit var tabBookmarks: TextView
    private lateinit var emptyView: TextView
    private lateinit var gridLayout: GridLayoutManager
    private lateinit var adapter: PageAdapter
    private var onlyBookmarks = false
    private var isDragging = false
    private var pendingRefreshAfterDrag = false
    @Volatile
    private var disposed = false
    var onDialogDismissed: (() -> Unit)? = null

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(UiKit.color(ctx, R.color.desk))
        }
        // Header
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(ctx, R.color.bar))
            setPadding(UiKit.dp(ctx, 16f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f))
        }
        titleView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(UiKit.color(ctx, R.color.icon))
            paint.isFakeBoldText = true
        }
        tabAll = UiKit.pillText(ctx, "全部页面") { onlyBookmarks = false; refresh() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(ctx, 14f)
            }
        }
        tabBookmarks = UiKit.pillText(ctx, "书签大纲") { onlyBookmarks = true; refresh() }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = UiKit.dp(ctx, 8f)
            }
        }
        val spacer = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
        val addBtn = UiKit.iconBtn(ctx, R.drawable.ic_add_sheet, "新增一页") {
            callbacks.onAddPageAfter(notebook.pages.lastIndex)
            refresh()
        }
        val closeBtn = UiKit.iconBtn(ctx, R.drawable.ic_close, "关闭") { dismiss() }
        header.addView(titleView)
        header.addView(tabAll)
        header.addView(tabBookmarks)
        header.addView(spacer)
        header.addView(addBtn)
        header.addView(closeBtn)
        root.addView(header)
        root.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 1f))
            setBackgroundColor(UiKit.color(ctx, R.color.bar_line))
        })

        val body = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        val dm = ctx.resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        val spans = (widthDp / 195f).toInt().coerceIn(2, 5)
        gridLayout = GridLayoutManager(ctx, spans)
        val rv = RecyclerView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            layoutManager = gridLayout
            setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 20f))
            clipToPadding = false
        }
        adapter = PageAdapter()
        rv.adapter = adapter

        emptyView = TextView(ctx).apply {
            text = "还没有添加书签\n在笔记顶部点击书签图标即可标记重点页"
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(UiKit.color(ctx, R.color.icon_dim))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
        }
        body.addView(rv)
        body.addView(emptyView)

        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN or ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0
        ) {
            private var dragFrom = -1
            private var dragTo = -1

            override fun isLongPressDragEnabled() = !onlyBookmarks

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) isDragging = true
            }

            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                val from = vh.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                if (dragFrom == -1) dragFrom = from
                dragTo = to
                val moved = adapter.entries.removeAt(from)
                adapter.entries.add(to, moved)
                adapter.notifyItemMoved(from, to)
                return true
            }

            override fun clearView(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(rv, viewHolder)
                isDragging = false
                if (dragFrom != -1 && dragTo != -1 && dragFrom != dragTo) {
                    callbacks.onMovePage(dragFrom, dragTo)
                    pendingRefreshAfterDrag = false
                    refresh()
                } else if (pendingRefreshAfterDrag) {
                    pendingRefreshAfterDrag = false
                    adapter.notifyDataSetChanged()
                }
                dragFrom = -1; dragTo = -1
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
        })
        touchHelper.attachToRecyclerView(rv)
        root.addView(body)

        setContentView(root)
        window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout((dm.widthPixels * 0.9f).toInt(), (dm.heightPixels * 0.86f).toInt())
        }
        setOnDismissListener {
            disposed = true
            thumbExec.shutdownNow()
            pendingThumbs.clear()
            thumbCache.evictAll()
            onDialogDismissed?.invoke()
        }
        refresh()
    }

    fun updateLayout() {
        val dm = ctx.resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        gridLayout.spanCount = (widthDp / 195f).toInt().coerceIn(2, 5)
        titleView.visibility = if (widthDp < 620) View.GONE else View.VISIBLE
        window?.setLayout((dm.widthPixels * 0.9f).toInt(), (dm.heightPixels * 0.86f).toInt())
    }

    fun refresh() {
        val bmCount = notebook.pages.count { it.bookmarked }
        titleView.text = "页面总览 · ${notebook.pages.size} 页"
        titleView.visibility = if (ctx.resources.configuration.screenWidthDp < 620) View.GONE else View.VISIBLE
        tabBookmarks.text = if (bmCount > 0) "书签大纲 ($bmCount)" else "书签大纲"
        fun styleTab(tv: TextView, active: Boolean) {
            tv.background = UiKit.rippleRound(ctx, UiKit.color(ctx, if (active) R.color.tool_sel else R.color.bar), 18f)
            tv.setTextColor(if (active) UiKit.color(ctx, R.color.brand) else UiKit.color(ctx, R.color.icon))
        }
        styleTab(tabAll, !onlyBookmarks)
        styleTab(tabBookmarks, onlyBookmarks)
        adapter.reload()
        emptyView.visibility = if (adapter.entries.isEmpty()) View.VISIBLE else View.GONE
    }

    private inner class PageAdapter : RecyclerView.Adapter<PageAdapter.VH>() {
        val entries = ArrayList<Pair<Int, Page>>()

        fun reload() {
            entries.clear()
            notebook.pages.forEachIndexed { idx, p ->
                if (!onlyBookmarks || p.bookmarked) entries.add(idx to p)
            }
            notifyDataSetChanged()
        }

        inner class VH(
            val container: LinearLayout,
            val frame: FrameLayout,
            val img: ImageView,
            val bmTag: TextView,
            val num: TextView,
            val more: ImageButton,
        ) : RecyclerView.ViewHolder(container)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val container = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(UiKit.dp(ctx, 8f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 10f))
            }
            val frame = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 210f))
                elevation = UiKit.dpF(ctx, 2f)
            }
            val img = ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(UiKit.dp(ctx, 3f), UiKit.dp(ctx, 3f), UiKit.dp(ctx, 3f), UiKit.dp(ctx, 3f))
            }
            val bmTag = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTextColor(Color.WHITE)
                setPadding(UiKit.dp(ctx, 7f), UiKit.dp(ctx, 2f), UiKit.dp(ctx, 7f), UiKit.dp(ctx, 2f))
                background = UiKit.roundBg(0xFFEF4444.toInt(), UiKit.dpF(ctx, 8f))
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                    topMargin = UiKit.dp(ctx, 8f); marginEnd = UiKit.dp(ctx, 8f)
                }
                visibility = View.GONE
            }
            frame.addView(img)
            frame.addView(bmTag)
            val footer = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiKit.dp(ctx, 4f)
                }
            }
            val num = TextView(ctx).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(UiKit.color(ctx, R.color.icon))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(UiKit.dp(ctx, 4f), 0, 0, 0)
            }
            val more = UiKit.iconBtn(ctx, R.drawable.ic_more, "页面操作", sizeDp = 32f, padDp = 5f) {}
            footer.addView(num)
            footer.addView(more)
            container.addView(frame)
            container.addView(footer)
            return VH(container, frame, img, bmTag, num, more)
        }

        override fun getItemCount() = entries.size

        override fun onBindViewHolder(h: VH, pos: Int) {
            val (realIdx, page) = entries[pos]
            val selected = realIdx == currentIndexProvider()
            val stroke = if (selected) UiKit.color(ctx, R.color.brand) else UiKit.color(ctx, R.color.bar_line)
            h.frame.background = UiKit.roundBg(UiKit.color(ctx, R.color.bar), UiKit.dpF(ctx, 8f), stroke, UiKit.dp(ctx, if (selected) 2.5f else 1f))
            val labelPart = if (page.bookmarkLabel.isNotBlank()) " · ${page.bookmarkLabel}" else if (selected) " · 当前" else ""
            h.num.text = "第 ${realIdx + 1} 页$labelPart"
            h.num.setTextColor(if (selected) UiKit.color(ctx, R.color.brand) else UiKit.color(ctx, R.color.icon))

            if (page.bookmarked) {
                h.bmTag.visibility = View.VISIBLE
                h.bmTag.text = page.bookmarkLabel.ifBlank { "书签" }
            } else {
                h.bmTag.visibility = View.GONE
            }

            val key = "${page.id}_${page.version}"
            h.img.tag = key
            val cached = thumbCache.get(key)
            if (cached != null && !cached.isRecycled) {
                h.img.setImageBitmap(cached)
            } else {
                h.img.setImageDrawable(ColorDrawable(page.bgColor))
                if (pendingThumbs.add(key)) {
                    val snap = page.snapshotCopy()
                    try {
                        thumbExec.execute {
                            if (disposed) {
                                App.ui { pendingThumbs.remove(key) }
                                return@execute
                            }
                            val bmp = try {
                                Exporter.renderPageBitmap(snap, dir, pdf, 300)
                            } catch (_: Throwable) {
                                null
                            }
                            App.ui {
                                pendingThumbs.remove(key)
                                if (bmp == null) return@ui
                                if (disposed) { bmp.recycle(); return@ui }
                                thumbCache.put(key, bmp)
                                if (h.img.tag == key) {
                                    h.img.setImageBitmap(bmp)
                                } else if (isDragging) {
                                    pendingRefreshAfterDrag = true
                                } else {
                                    val idx = entries.indexOfFirst { "${it.second.id}_${it.second.version}" == key }
                                    if (idx >= 0) adapter.notifyItemChanged(idx)
                                }
                            }
                        }
                    } catch (_: RejectedExecutionException) {
                        pendingThumbs.remove(key)
                    }
                }
            }

            h.frame.setOnClickListener {
                callbacks.onJumpToPage(realIdx)
                dismiss()
            }
            h.more.setOnClickListener { anchor ->
                anchor.panel {
                    section("第 ${realIdx + 1} 页")
                    item(if (page.bookmarked) "取消书签" else "添加书签", R.drawable.ic_mark) {
                        callbacks.onToggleBookmark(realIdx)
                        refresh()
                    }
                    item("纸张模板与颜色", R.drawable.ic_palette) { callbacks.onStylePage(realIdx) }
                    item("扩展页边留白", R.drawable.ic_margin) { callbacks.onMarginPage(realIdx) }
                    item("导出此页为 PNG", R.drawable.ic_image) { callbacks.onExportPagePng(realIdx) }
                    section("整理页面")
                    item("在此页后插入新页", R.drawable.ic_add_sheet) { callbacks.onAddPageAfter(realIdx); refresh() }
                    item("复制此页", R.drawable.ic_copy) { callbacks.onDuplicatePage(realIdx); refresh() }
                    if (!onlyBookmarks && realIdx > 0) item("向前移动一页", R.drawable.ic_upload) {
                        callbacks.onMovePage(realIdx, realIdx - 1)
                        refresh()
                    }
                    if (!onlyBookmarks && realIdx < notebook.pages.lastIndex) item("向后移动一页", R.drawable.ic_download) {
                        callbacks.onMovePage(realIdx, realIdx + 1)
                        refresh()
                    }
                    item("删除此页", R.drawable.ic_delete, danger = true) { callbacks.onDeletePage(realIdx); refresh() }
                }
            }
        }
    }
}
