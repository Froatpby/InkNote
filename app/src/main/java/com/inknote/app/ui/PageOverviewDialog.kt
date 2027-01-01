package com.inknote.app.ui

import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.TextUtils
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
        fun onDeletePages(indices:Set<Int>): (() -> Boolean)?
        fun onExportPages(indices: IntArray)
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
    private val header = LinearLayout(ctx)
    private val jumpLine = LinearLayout(ctx)
    private val jumpControls = PageJumpControls(ctx, ::openPage).apply {
        addView(UiKit.pillText(ctx, "跳转") { submit() }.apply {
            setTextColor(Color.WHITE)
            paint.isFakeBoldText = true
            background = UiKit.rippleRound(ctx, UiKit.color(ctx, R.color.brand), 12f)
        }, LinearLayout.LayoutParams(-2, dp(38)).apply { marginStart = dp(10) })
    }
    private lateinit var titleView: TextView
    private lateinit var tabAll: TextView
    private lateinit var tabBookmarks: TextView
    private lateinit var emptyView: TextView
    private lateinit var gridLayout: GridLayoutManager
    private lateinit var adapter: PageAdapter
    private var onlyBookmarks = false
    private var allPagesPosition: android.os.Parcelable? = null
    private var flinging = false
    private var bookmarkCount=0
    private var selecting=false
    private val chosen=linkedSetOf<Page>()
    private val selectButton=UiKit.pillText(ctx,"多选") { selectionMode(!selecting) }
    private val batch=LinearLayout(ctx)
    private val toggleAll=UiKit.pillText(ctx,"全选") {
        if(chosen.size==adapter.itemCount) chosen.clear()
        else adapter.entries.forEach { chosen.add(it.second) }
        updateSelection()
    }
    private val byNumber=UiKit.pillText(ctx,"按页码") { selectNumbers() }
    private val exportSelected=UiKit.pillText(ctx,"导出 PDF") {
        val indices=notebook.pages.indices.filter { notebook.pages[it] in chosen }
        if (indices.isNotEmpty() && indices.size == chosen.size) callbacks.onExportPages(indices.toIntArray())
        else refresh()
    }
    private val undoDeletion=UiKit.pillText(ctx,"").apply {
        visibility=View.GONE
        setTextColor(UiKit.color(ctx,R.color.brand))
        accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val hideUndo=Runnable {
        undoDeletion.visibility=View.GONE
        undoDeletion.setOnClickListener(null)
    }
    private val deleteSelected=UiKit.pillText(ctx,"删除所选") { confirmDeletion(chosen.toSet()) }
    private lateinit var addBtn:ImageButton
    private fun dp(n:Int)=UiKit.dp(ctx,n.toFloat())
    @Volatile
    private var disposed = false
    var onDialogDismissed: (() -> Unit)? = null

    init {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBg(UiKit.color(ctx, R.color.desk), UiKit.dpF(ctx, 18f))
            clipToOutline = true
        }
        header.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(UiKit.color(ctx, R.color.bar))
            setPadding(dp(10), dp(8), dp(8), dp(8))
        }
        titleView = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(UiKit.color(ctx, R.color.icon))
            paint.isFakeBoldText = true
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6), 0, dp(12), 0)
        }
        tabAll = UiKit.pillText(ctx, "全部页面") { switchTab(false) }
        tabBookmarks = UiKit.pillText(ctx, "书签大纲") { switchTab(true) }
        val tabs = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(LinearLayout(ctx).apply {
                setPadding(dp(3), dp(3), dp(3), dp(3))
                background = UiKit.roundBg(UiKit.color(ctx, R.color.desk), dp(15).toFloat())
                addView(tabAll)
                addView(tabBookmarks)
            })
        }
        addBtn = UiKit.iconBtn(ctx, R.drawable.ic_add_sheet, "新增一页") {
            callbacks.onAddPageAfter(notebook.pages.lastIndex)
            revealNewPage()
        }
        val closeBtn = UiKit.iconBtn(ctx, R.drawable.ic_close, "关闭") { dismiss() }
        header.addView(titleView)
        header.addView(tabs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        selectButton.setTextColor(UiKit.color(ctx,R.color.brand))
        selectButton.background=UiKit.rippleRound(ctx,UiKit.color(ctx,R.color.tool_sel),12f)
        header.addView(selectButton)
        header.addView(addBtn)
        header.addView(closeBtn)
        root.addView(header)
        root.addView(jumpLine.apply {
            setBackgroundColor(UiKit.color(ctx, R.color.bar))
            setPadding(dp(8), 0, dp(14), dp(6))
        }, -1, -2)
        batch.apply {
            gravity=Gravity.CENTER_VERTICAL
            setPadding(dp(12),0,dp(12),dp(10))
            setBackgroundColor(UiKit.color(ctx,R.color.bar))
            addView(toggleAll)
            addView(byNumber)
            addView(Space(ctx),LinearLayout.LayoutParams(0,1,1f))
            exportSelected.setTextColor(UiKit.color(ctx,R.color.brand))
            addView(exportSelected)
            deleteSelected.setTextColor(Color.WHITE)
            deleteSelected.background=UiKit.rippleRound(ctx,0xffb63232.toInt(),12f)
            addView(deleteSelected)
        }
        val batchScroll=HorizontalScrollView(ctx).apply {
            isFillViewport=true
            addView(batch)
        }
        root.addView(batchScroll,-1,-2)
        root.addView(undoDeletion,-1,-2)
        setOnKeyListener { _,code,event ->
            if(selecting && code==android.view.KeyEvent.KEYCODE_BACK) {
                if(event.action==android.view.KeyEvent.ACTION_UP) selectionMode(false)
                true
            } else false
        }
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
            setHasFixedSize(true)
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(list: RecyclerView, state: Int) {
                    flinging = state == RecyclerView.SCROLL_STATE_SETTLING
                    if (!flinging) {
                        for (i in 0 until list.childCount) {
                            val holder = list.getChildViewHolder(list.getChildAt(i)) as PageAdapter.VH
                            this@PageOverviewDialog.adapter.resumePreview(holder)
                        }
                    }
                }
            })
            setPadding(dp(12), 0, dp(12), 0)
        }
        adapter = PageAdapter()
        rv.adapter = adapter

        emptyView = TextView(ctx).apply {
            text = "还没有添加书签\n在全部页面中点缩略图下方的更多按钮，即可添加书签"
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

            override fun isLongPressDragEnabled() = !onlyBookmarks && !selecting

            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                if(selecting || onlyBookmarks) return false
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
                if (dragFrom != -1 && dragTo != -1 && dragFrom != dragTo) {
                    callbacks.onMovePage(dragFrom, dragTo)
                    refresh()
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
            setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            setLayout((dm.widthPixels * 0.9f).toInt(), (dm.heightPixels * 0.86f).toInt())
        }
        setOnDismissListener {
            disposed = true
            undoDeletion.removeCallbacks(hideUndo)
            hideUndo.run()
            thumbExec.shutdownNow()
            thumbCache.evictAll()
            onDialogDismissed?.invoke()
        }
        refresh()
        revealCurrentPage()
    }

    private fun openPage(index: Int) {
        if (selecting || index !in notebook.pages.indices || disposed) return
        callbacks.onJumpToPage(index)
        dismiss()
    }

    private fun revealCurrentPage() {
        val current = currentIndexProvider()
        if (current !in notebook.pages.indices) return
        val row = current / gridLayout.spanCount
        val preceding = if (ctx.resources.configuration.screenHeightDp >= 740) 1 else 0
        gridLayout.scrollToPositionWithOffset((row - preceding).coerceAtLeast(0) * gridLayout.spanCount, 0)
    }

    private fun revealNewPage() {
        onlyBookmarks = false
        allPagesPosition = null
        refresh()
        revealCurrentPage()
    }

    private fun switchTab(bookmarks: Boolean) {
        if (onlyBookmarks == bookmarks) {
            if (bookmarks) gridLayout.scrollToPositionWithOffset(0, 0) else revealCurrentPage()
            return
        }
        if (bookmarks) allPagesPosition = gridLayout.onSaveInstanceState()
        onlyBookmarks = bookmarks
        refresh()
        if (bookmarks) gridLayout.scrollToPositionWithOffset(0, 0)
        else {
            allPagesPosition?.let { gridLayout.onRestoreInstanceState(it) }
            allPagesPosition = null
        }
    }

    fun updateLayout() {
        val dm = ctx.resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density
        gridLayout.spanCount = (widthDp / 195f).toInt().coerceIn(2, 5)
        updateHeader()
        window?.setLayout((dm.widthPixels * 0.9f).toInt(), (dm.heightPixels * 0.86f).toInt())
    }

    fun refresh() {
        bookmarkCount=notebook.pages.count { it.bookmarked }
        jumpControls.bind(notebook.pages.size, currentIndexProvider())
        fun styleTab(tv: TextView, active: Boolean) {
            tv.isSelected = active
            tv.paint.isFakeBoldText = active
            tv.background = UiKit.rippleRound(ctx, if (active) UiKit.color(ctx, R.color.bar) else Color.TRANSPARENT, 12f)
            tv.setTextColor(UiKit.color(ctx, if (active) R.color.brand else R.color.icon_dim))
        }
        styleTab(tabAll, !onlyBookmarks)
        styleTab(tabBookmarks, onlyBookmarks)
        adapter.reload()
        if(selecting) chosen.retainAll(adapter.entries.mapTo(hashSetOf()) { it.second })
        updateHeader()
        emptyView.visibility = if (adapter.entries.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun selectionMode(enabled:Boolean) {
        val first = gridLayout.findFirstVisibleItemPosition()
        val offset = gridLayout.findViewByPosition(first)?.let { gridLayout.getDecoratedTop(it) - gridLayout.paddingTop }
        selecting=enabled
        chosen.clear()
        updateSelection()
        if (offset != null && first != RecyclerView.NO_POSITION) {
            gridLayout.scrollToPositionWithOffset(first, offset)
        }
    }

    private fun updateHeader() {
        val width=ctx.resources.configuration.screenWidthDp
        val compact=width<500
        val showJump = !selecting && notebook.pages.size > 1
        val inline = width >= 920 * ctx.resources.configuration.fontScale.coerceAtLeast(1f)
        val slot = if (inline) header else jumpLine
        if (jumpControls.parent !== slot) {
            (jumpControls.parent as? ViewGroup)?.removeView(jumpControls)
            if (inline) header.addView(jumpControls, 2, LinearLayout.LayoutParams(dp(310), -2).apply {
                marginEnd = dp(16)
            }) else jumpLine.addView(jumpControls, -1, -2)
        }
        jumpControls.visibility = if (showJump) View.VISIBLE else View.GONE
        jumpLine.visibility = if (showJump && !inline) View.VISIBLE else View.GONE
        titleView.maxWidth = dp(if (selecting) (width * .9f).toInt() - 180 else width / 4).coerceAtLeast(dp(80))
        titleView.visibility=if(selecting || width>=620) View.VISIBLE else View.GONE
        titleView.text=if(selecting) ctx.getString(R.string.pages_selected,chosen.size)
            else ctx.getString(R.string.pages_overview,notebook.pages.size)
        (tabAll.parent as View).visibility=if(selecting) View.GONE else View.VISIBLE
        addBtn.visibility=if(selecting) View.GONE else View.VISIBLE
        if(!selecting) {
            val padding=dp(if(compact) 8 else 12)
            tabAll.setPadding(padding,0,padding,0)
            tabBookmarks.setPadding(padding,0,padding,0)
            tabAll.text=if(compact) "全部" else "全部页面"
            val label=if(compact) "书签" else "书签大纲"
            tabBookmarks.text=if(bookmarkCount==0) label else "$label ($bookmarkCount)"
        }
        selectButton.text=if(selecting) "取消多选" else "多选"
        selectButton.isEnabled=selecting || adapter.itemCount>0
        selectButton.alpha=if(selectButton.isEnabled) 1f else .45f
        (batch.parent as View).visibility=if(selecting) View.VISIBLE else View.GONE
        byNumber.visibility=if(onlyBookmarks) View.GONE else View.VISIBLE
        toggleAll.text=when {
            chosen.size==adapter.itemCount -> "取消全选"
            onlyBookmarks -> "全选书签页"
            else -> "全选"
        }
        deleteSelected.isEnabled=chosen.isNotEmpty()
        deleteSelected.alpha=if(chosen.isEmpty()) .4f else 1f
        exportSelected.isEnabled=deleteSelected.isEnabled
        exportSelected.alpha=deleteSelected.alpha
        deleteSelected.text=if(compact) "删除" else "删除所选"
    }

    private fun updateSelection(only:Int?=null) {
        updateHeader()
        if(only!=null) adapter.notifyItemChanged(only,"selection")
        else adapter.notifyItemRangeChanged(0,adapter.itemCount,"selection")
    }

    private fun selectNumbers() {
        val field=EditText(ctx).apply { hint="例如 2-6，9，12";isSingleLine=true }
        val dialog=AlertDialog.Builder(ctx).setTitle("按页码追加选择")
            .setView(FrameLayout(ctx).apply { setPadding(dp(20),dp(6),dp(20),0);addView(field) })
            .setNegativeButton("取消",null).setPositiveButton("选中",null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val pages=runCatching { Exporter.parsePages(field.text.toString(),notebook.pages.size) }.getOrNull()
            if(pages==null || pages.isEmpty()) {
                field.error="请输入 1 到 ${notebook.pages.size} 之间的页码或范围"
                return@setOnClickListener
            }
            for(i in pages) chosen.add(notebook.pages[i])
            updateSelection()
            dialog.dismiss()
        }
    }

    private fun confirmDeletion(pages:Set<Page>) {
        if(pages.isEmpty()) return
        val indices=notebook.pages.indices.filter { notebook.pages[it] in pages }
        if(indices.size!=pages.size) { refresh();return }
        val groups=ArrayList<String>()
        var start=indices.first()
        var last=start
        fun group() { groups.add(if(start==last) (start+1).toString() else "${start+1}–${last+1}") }
        for(i in indices.drop(1)) {
            if(i!=last+1) { group();start=i }
            last=i
        }
        group()
        val range=groups.joinToString("、",limit=12,truncated="…")
        val message=buildString {
            append("第 $range 页")
            if(indices.size==notebook.pages.size) append("\n将保留一张空白页。")
            if(pages.any { WrongBooks.key(it,notebook.id)!=null })
                append("\n这些错题页的练习、解析和关联卡片会一同删除，原笔记保留。")
            append("\n删除后可在此处或返回编辑器撤销。")
        }
        AlertDialog.Builder(ctx).setTitle("删除选中的 ${indices.size} 页？").setMessage(message)
            .setNegativeButton("取消",null).setPositiveButton("删除") { _,_ ->
                if(!isShowing) return@setPositiveButton
                if(indices.any { notebook.pages.getOrNull(it) !in pages }) {
                    Toast.makeText(ctx,"页面已变化，请重新选择",Toast.LENGTH_SHORT).show()
                } else {
                    callbacks.onDeletePages(indices.toSet())?.let { undo ->
                        selecting=false
                        chosen.clear()
                        undoDeletion.removeCallbacks(hideUndo)
                        undoDeletion.text=ctx.getString(R.string.pages_removed_undo,indices.size)
                        undoDeletion.visibility=View.VISIBLE
                        undoDeletion.setOnClickListener {
                            undoDeletion.removeCallbacks(hideUndo)
                            hideUndo.run()
                            if (!undo()) Toast.makeText(ctx,"页面已变化，请返回编辑器按顺序撤销",Toast.LENGTH_SHORT).show()
                            refresh()
                        }
                        undoDeletion.postDelayed(hideUndo,8000)
                    }
                }
                refresh()
            }.show()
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
            val check: ImageView,
            val num: TextView,
            val more: ImageButton,
        ) : RecyclerView.ViewHolder(container) {
            var render: java.util.concurrent.Future<*>? = null
            var deferredPage: Page? = null
        }

        override fun onViewAttachedToWindow(holder: VH) {
            super.onViewAttachedToWindow(holder)
            resumePreview(holder)
        }

        override fun onViewRecycled(holder: VH) {
            holder.render?.cancel(false)
            holder.render = null
            holder.deferredPage = null
            holder.img.tag = null
            holder.img.setImageDrawable(null)
            super.onViewRecycled(holder)
        }

        private fun loadPreview(h: VH, page: Page) {
            val key = "${page.id}_${page.version}"
            if (h.img.tag == key) return
            h.render?.cancel(false)
            h.render = null
            h.deferredPage = null
            h.img.tag = key
            val cached = thumbCache.get(key)
            if (cached != null && !cached.isRecycled) {
                h.img.setImageBitmap(cached)
                return
            }
            h.img.setImageDrawable(ColorDrawable(page.bgColor))
            h.deferredPage = page
            if (h.itemView.isAttachedToWindow) resumePreview(h)
        }

        fun resumePreview(h: VH) {
            if (flinging || disposed) return
            val page = h.deferredPage ?: return
            val key = h.img.tag as? String ?: return
            h.deferredPage = null
            val snap = page.snapshotCopy()
            try {
                h.render = thumbExec.submit {
                    if (disposed) return@submit
                    val bmp = try { Exporter.renderPageBitmap(snap, dir, pdf, 300) }
                    catch (_: Exception) { null }
                    catch (_: OutOfMemoryError) { null }
                    App.ui {
                        if (disposed) { bmp?.recycle(); return@ui }
                        if (bmp != null) thumbCache.put(key, bmp)
                        if (h.img.tag === key) {
                            h.render = null
                            if (bmp != null) h.img.setImageBitmap(bmp) else h.img.tag = null
                        }
                    }
                }
            } catch (_: RejectedExecutionException) {
                h.img.tag = null
            }
        }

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
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                setPadding(UiKit.dp(ctx, 7f), UiKit.dp(ctx, 2f), UiKit.dp(ctx, 7f), UiKit.dp(ctx, 2f))
                background = UiKit.roundBg(UiKit.color(ctx, R.color.brand_dark), UiKit.dpF(ctx, 8f))
                layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(9); marginEnd = dp(9); marginStart = dp(38)
                }
                visibility = View.GONE
            }
            frame.addView(if (DocumentRotation.read(notebook.id) == 0) img else DocumentViewport(img, notebook.id))
            frame.addView(bmTag)
            val check=ImageView(ctx).apply {
                setImageResource(R.drawable.ic_check)
                setColorFilter(Color.WHITE)
                setPadding(dp(3),dp(3),dp(3),dp(3))
                importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            frame.addView(check,FrameLayout.LayoutParams(dp(24),dp(24),Gravity.TOP or Gravity.START).apply {
                marginStart=dp(9);topMargin=dp(9)
            })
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
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                minHeight = dp(36)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(UiKit.dp(ctx, 4f), 0, 0, 0)
            }
            val more = UiKit.iconBtn(ctx, R.drawable.ic_more, "页面操作", sizeDp = 36f, padDp = 7f) {}
            footer.addView(num)
            footer.addView(more)
            container.addView(frame)
            container.addView(footer)
            return VH(container, frame, img, bmTag, check, num, more)
        }

        override fun getItemCount() = entries.size

        override fun onBindViewHolder(h: VH, pos: Int, payloads: MutableList<Any>) {
            if (payloads.isNotEmpty() && payloads.all { it == "selection" }) bindSelection(h, pos)
            else onBindViewHolder(h, pos)
        }

        private fun bindSelection(h: VH, pos: Int) {
            val (realIdx, page) = entries[pos]
            val current=realIdx==currentIndexProvider()
            val selected=if(selecting) page in chosen else current
            h.check.visibility=if(selecting) View.VISIBLE else View.GONE
            if(selecting) {
                h.check.imageAlpha=if(selected) 255 else 0
                val accent=UiKit.color(ctx,R.color.brand)
                h.check.background=UiKit.roundBg(if(selected) accent else Color.WHITE,dp(7).toFloat(),accent,dp(2))
            }
            h.more.visibility=if(selecting) View.GONE else View.VISIBLE
            h.frame.isSelected=selecting && selected
            h.frame.contentDescription="第 ${realIdx+1} 页"+if(!selecting) "" else if(selected) "，已选中" else "，未选中"
            val stroke = if (selected) UiKit.color(ctx, R.color.brand) else UiKit.color(ctx, R.color.bar_line)
            h.frame.background = UiKit.roundBg(UiKit.color(ctx, R.color.bar), UiKit.dpF(ctx, 8f), stroke, UiKit.dp(ctx, if (selected) 2.5f else 1f))
            h.num.paint.isFakeBoldText = selected
            h.num.setTextColor(if (selected) UiKit.color(ctx, R.color.brand) else UiKit.color(ctx, R.color.icon))
        }

        override fun onBindViewHolder(h: VH, pos: Int) {
            val (realIdx, page) = entries[pos]
            bindSelection(h, pos)
            h.num.text = "第 ${realIdx + 1} 页" + if (realIdx == currentIndexProvider()) " · 当前" else ""

            if (page.bookmarked) {
                h.bmTag.visibility = View.VISIBLE
                h.bmTag.text = page.bookmarkLabel.ifBlank { "书签" }
                h.bmTag.tooltipText = h.bmTag.text
            } else {
                h.bmTag.visibility = View.GONE
            }

            loadPreview(h, page)

            h.frame.setOnClickListener {
                val pos=h.bindingAdapterPosition
                if(pos==RecyclerView.NO_POSITION) return@setOnClickListener
                if(selecting) {
                    if(!chosen.add(page)) chosen.remove(page)
                    updateSelection(pos)
                } else {
                    openPage(realIdx)
                }
            }
            h.num.setOnClickListener { h.frame.performClick() }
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
                    item("在此页后插入新页", R.drawable.ic_add_sheet) { callbacks.onAddPageAfter(realIdx); revealNewPage() }
                    item("复制此页", R.drawable.ic_copy) { callbacks.onDuplicatePage(realIdx); revealNewPage() }
                    if (!onlyBookmarks && realIdx > 0) item("向前移动一页", R.drawable.ic_upload) {
                        callbacks.onMovePage(realIdx, realIdx - 1)
                        refresh()
                    }
                    if (!onlyBookmarks && realIdx < notebook.pages.lastIndex) item("向后移动一页", R.drawable.ic_download) {
                        callbacks.onMovePage(realIdx, realIdx + 1)
                        refresh()
                    }
                    item("删除此页", R.drawable.ic_delete, danger = true) { confirmDeletion(setOf(page)) }
                }
            }
        }
    }
}
