package com.inknote.app.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.util.AtomicFile
import android.view.*
import android.widget.*
import com.inknote.app.App
import com.inknote.app.Prefs
import kotlin.math.roundToInt
import com.inknote.app.R
import com.inknote.app.data.NotebookSerializer
import com.inknote.app.data.Repo
import com.inknote.app.data.scratchFile
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.OverlayView
import com.inknote.app.ink.Tool
import com.inknote.app.model.*

@SuppressLint("ClickableViewAccessibility")
internal class ScratchPad(ctx: Context, val owner: String,
                          gestures: InkCanvasView.Listener = object : InkCanvasView.Listener {}) : LinearLayout(ctx) {
    var onDocked: (() -> Unit)? = null
    var onMove: ((other: Boolean) -> Unit)? = null
    var onSaveNote: (() -> Unit)? = null
    private val moveToOther: TextView
    private var otherAvailable = false
    private val row = LinearLayout(ctx).apply { gravity = Gravity.CENTER_VERTICAL }
    private val moreTools = LinearLayout(ctx).apply { gravity = Gravity.CENTER }
    private val secondRow = FrameLayout(ctx)
    private val lowerParams = FrameLayout.LayoutParams(-1,-1)
    private val inlineParams = LayoutParams(-2,-1)
    private val dockButton: ImageButton
    private val file = AtomicFile(scratchFile(ctx,owner))
    private val book = if (file.baseFile.exists() || java.io.File(file.baseFile.path+".bak").exists()) file.openRead().use { NotebookSerializer.read(owner,it) }
        else Notebook(owner,"草稿纸", arrayListOf(Page(template=Template.DOTTED, width=600f,height=480f,isInfinite=true)))
    val cv = InkCanvasView(ctx)
    private var lastPen = Tool.PEN
    private var title = "草稿纸"
    private fun dp(size:Int)=UiKit.dp(context,size.toFloat())
    private var revision = 0L
    @Volatile private var saved = 0L
    private val saveLater = Runnable {
        val version = revision
        if (version > saved) {
            val snap = snapshot() ?: return@Runnable showSaveError()
            App.saveBg {
                val ok = write(snap, version)
                App.ui {
                    if (!ok && version > saved) showSaveError()
                    else if (saved >= revision) retry.visibility = GONE
                }
            }
        }
    }
    private var placed = false
    private val density = resources.displayMetrics.density
    private var preferred = Prefs.scratchSize(owner)
    private val minWidthPx = dp(300)
    private val minHeightPx = dp(168)
    private val saveLabel = ctx.command("草稿纸") {}
    private val retry = UiKit.saveRetry(ctx, "草稿") { save() }
    init {
        orientation=VERTICAL
        isMotionEventSplittingEnabled=false
        isClickable=true
        setPadding(dp(2),dp(2),dp(2),dp(2))
        background=UiKit.roundBg(UiKit.color(ctx,R.color.bar),dp(13).toFloat(),UiKit.color(ctx,R.color.bar_line),dp(1))
        elevation=dp(9).toFloat()
        clipToOutline=true
        addView(row,LayoutParams(-1,dp(43)))
        addView(secondRow,LayoutParams(-1,dp(36)))
        addView(retry,LayoutParams(-1,-2))
        row.addView(resizeHandle(topLeft = true), LayoutParams(dp(34), dp(36)))
        saveLabel.apply {
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            textSize=13f
            setTextColor(UiKit.color(ctx,R.color.brand))
            setPadding(dp(2),0,0,0)
            contentDescription="草稿纸，拖动标题移动"
            tooltipText="拖动标题移动，拖动左上角或右下角调整大小"
            var dx=0f; var dy=0f
            setOnTouchListener { _,event ->
                val board=this@ScratchPad
                when(event.actionMasked){
                    MotionEvent.ACTION_DOWN -> { dx=event.rawX-board.x;dy=event.rawY-board.y }
                    MotionEvent.ACTION_MOVE -> board.move(event.rawX-dx,event.rawY-dy)
                }
                true
            }
        }
        row.addView(saveLabel,LayoutParams(0,-1,1f))
        fun button(icon:Int,name:String,run:(View)->Unit) = UiKit.iconBtn(ctx,icon,name,36f,9f,run).also {
            row.addView(it, LayoutParams(dp(34), dp(36)))
        }
        val pen=button(R.drawable.ic_pen,"草稿笔"){}
        val erase=button(R.drawable.ic_eraser,"草稿橡皮"){}
        val lasso=button(R.drawable.ic_lasso,"草稿套索"){}
        val undo=button(R.drawable.ic_undo,"撤销草稿"){cv.undoAction()}
        val redo=button(R.drawable.ic_redo,"重做草稿"){cv.redoAction()}
        val tools = listOf(pen, erase, lasso, undo, redo)
        fun TextView.fitLabel() {
            maxLines = 1
            setHorizontallyScrolling(false)
            textSize = 13f
            setAutoSizeTextTypeUniformWithConfiguration(dp(10), textSize.roundToInt().coerceAtLeast(dp(11)),
                1, android.util.TypedValue.COMPLEX_UNIT_PX)
        }
        fun send(destination: String, other: Boolean = false) = UiKit.pillText(ctx, "移至$destination") { onMove?.invoke(other) }.apply {
            fitLabel()
            contentDescription = "移动到$destination"
            tooltipText = contentDescription
            visibility = GONE
            setPadding(dp(8), 0, dp(8), 0)
            setTextColor(UiKit.color(ctx, R.color.brand))
            background = UiKit.rippleRound(ctx, UiKit.color(ctx, R.color.tool_sel), 18f)
            moreTools.addView(this, LayoutParams(dp(74), dp(34)).apply {
                if (other) marginStart = dp(4)
            })
        }
        val move = send("正文")
        moveToOther = send("对屏", true)
        fun direct(label: String, description: String, action: () -> Unit) = ctx.command(label) { action() }.apply {
            contentDescription = description
            tooltipText = description
            fitLabel()
            setPadding(0,0,0,0)
            moreTools.addView(this, LayoutParams(dp(46),dp(34)))
        }
        moreTools.addView(UiKit.dividerV(ctx,16f))
        direct("全选","全选草稿") {
            if (!cv.selectPageContents()) Toast.makeText(ctx,"没有可选的笔迹",Toast.LENGTH_SHORT).show()
        }
        direct("另存","另存为新笔记") { onSaveNote?.invoke() }
        val clear = direct("清空","清空草稿") { cv.clearPage(0) }
            .apply { setTextColor(UiKit.color(ctx,R.color.danger)) }
        row.addView(moreTools, inlineParams)
        val cancel = button(R.drawable.ic_close, "取消草稿选区") { cv.clearSelection() }.apply { visibility = GONE }
        dockButton = button(R.drawable.ic_scratch_dock,"收起草稿纸"){ collapse() }.apply {
            tooltipText = "收至屏幕边缘，点侧边按钮展开"
        }
        fun updateTool(tool:Tool) {
            if (tool.kind != null) lastPen = tool
            for ((button,kind) in listOf(pen to Tool.PEN,erase to Tool.ERASER,lasso to Tool.LASSO)) {
                val on=kind==tool.sheetButton
                button.isSelected=on
                button.background=UiKit.rippleRound(ctx,if (on) UiKit.color(ctx,R.color.tool_sel) else Color.TRANSPARENT,18f)
                button.setColorFilter(UiKit.color(ctx,if(on) R.color.brand else R.color.icon))
            }
        }
        fun select(tool: Tool) {
            cv.tool = tool
            updateTool(tool)
        }
        pen.bindWritingPen(::select)
        erase.setOnClickListener{ select(Tool.ERASER) }
        lasso.setOnClickListener { select(if (cv.tool == Tool.LASSO) lastPen else Tool.LASSO) }
        lasso.tooltipText = "圈选后拖出复制，点按钮移动"
        select(Tool.PEN)
        val stage=FrameLayout(ctx)
        addView(stage,LayoutParams(-1,0,1f))
        val overlay=OverlayView(ctx)
        cv.displayWhite=Palette.current.paper
        cv.overlay=overlay
        stage.addView(cv,FrameLayout.LayoutParams(-1,-1))
        stage.addView(overlay,FrameLayout.LayoutParams(-1,-1))
        stage.addView(resizeHandle(topLeft = false),
            FrameLayout.LayoutParams(dp(36), dp(36), Gravity.BOTTOM or Gravity.END))
        cv.scratchResizeAnchor = .5f
        cv.setFrameColor(UiKit.color(ctx, R.color.brand))
        cv.listener=object:InkCanvasView.Listener by gestures {
            override fun onToolChanged(tool: Tool) = updateTool(tool)
            override fun onSelectionChanged(screenRect: RectF?) {
                val selected = cv.selection != null
                if (selected == (move.visibility == VISIBLE)) return
                tools.forEach { it.visibility = if (selected) GONE else VISIBLE }
                clear.visibility = if (selected) GONE else VISIBLE
                moveToOther.visibility = if (selected && otherAvailable) VISIBLE else GONE
                move.visibility = if (selected) VISIBLE else GONE
                cancel.visibility = move.visibility
                saveLabel.text = if (selected) "拖出复制" else title
            }
            override fun onUndoChanged(canUndo:Boolean,canRedo:Boolean) {
                undo.isEnabled=canUndo; undo.alpha=if(canUndo) 1f else .35f
                redo.isEnabled=canRedo; redo.alpha=if(canRedo) 1f else .35f
            }
            override fun onContentChanged() {
                revision++
                removeCallbacks(saveLater)
                postDelayed(saveLater,900)
            }
        }
        cv.setDocument(book,ctx.noBackupFilesDir,null)
        cv.listener?.onUndoChanged(false,false)
    }

    private fun snapshot() = try {
        Notebook(book.id, book.title, ArrayList(cv.snapshotPages()))
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun write(snap: Notebook, version: Long): Boolean {
        return try {
            synchronized(file) {
                if (version <= saved) return true
                Repo.atomicWrite(file.baseFile) { NotebookSerializer.write(snap, it) }
                saved = version
            }
            true
        } catch (_: OutOfMemoryError) {
            false
        } catch (e: Exception) {
            android.util.Log.w("InkNote", "草稿保存失败", e)
            false
        }
    }

    private fun showSaveError() {
        retry.visibility = VISIBLE
    }

    fun save(): Boolean {
        removeCallbacks(saveLater)
        if (revision <= saved || snapshot()?.let { write(it, revision) } == true) {
            retry.visibility = GONE
            return true
        }
        showSaveError()
        return false
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val split = MeasureSpec.getSize(widthMeasureSpec) < dp(464)
        if (split != (moreTools.parent === secondRow)) {
            (moreTools.parent as ViewGroup).removeView(moreTools)
            if (split) secondRow.addView(moreTools,lowerParams)
            else row.addView(moreTools,row.childCount-2,inlineParams)
        }
        secondRow.visibility = if (split) VISIBLE else GONE
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun setOwnerTitle(title: String?, other: Boolean) {
        otherAvailable = other
        moveToOther.visibility = if (other && cv.selection != null) VISIBLE else GONE
        this.title = if (title.isNullOrBlank()) "草稿纸" else "草稿纸 · $title"
        if (cv.selection == null) saveLabel.text = this.title
        saveLabel.contentDescription = "${this.title}，拖动标题移动"
    }

    fun finishTransfer() {
        cv.tool = lastPen
        cv.listener?.onToolChanged(lastPen)
        collapse()
    }

    fun saveAsNote(activity: Activity, sourceTitle: String) {
        if (cv.inputInProgress || !save()) return
        val page = cv.notebook?.pages?.firstOrNull()?.snapshotCopy(newId()) ?: return
        if (page.items.isEmpty()) return activity.notice("草稿纸还是空的")
        val field = EditText(context).apply {
            isSingleLine = true
            hint = "笔记名称"
            setText(context.getString(R.string.scratch_note_name, sourceTitle))
            selectAll()
        }
        val box = FrameLayout(context).apply {
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(field)
        }
        AlertDialog.Builder(activity).setTitle("整份草稿另存为无界笔记").setView(box)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).show().apply {
                getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val name = field.text.toString().trim()
                    if (name.isEmpty()) {
                        field.error = "请输入笔记名称"
                        return@setOnClickListener
                    }
                    dismiss()
                    activity.prepare("正在保存笔记…", {
                        val identity = Matrix()
                        for (index in page.items.indices) {
                            val item = page.items[index]
                            val copy = if (item is Stroke) item.withWidth(item.width) else item.transformed(identity)
                            copy.uid = newId()
                            page.items[index] = copy
                        }
                        val note = Notebook(newId(), name, arrayListOf(page))
                        Repo.publishBook(note, owner)
                    }) { activity.notice("已保存到书架 · ${it.name}") }
                }
            }
    }

    fun expand(primary: View, dockLeft: Boolean) {
        dockButton.scaleX = if (dockLeft) -1f else 1f
        visibility = VISIBLE
        bringToFront()
        fit(primary)
    }

    fun collapse() {
        if (visibility != VISIBLE || !save()) return
        visibility = GONE
        onDocked?.invoke()
    }
    private fun move(tx:Float,ty:Float){
        val host=parent as? View ?: return
        x=tx.coerceIn(0f,(host.width-layoutParams.width).coerceAtLeast(0).toFloat())
        y=ty.coerceIn(0f,(host.height-layoutParams.height).coerceAtLeast(0).toFloat())
    }
    private fun resizeHandle(topLeft: Boolean) = ImageView(context).apply {
        setImageResource(R.drawable.ic_resize_corner)
        setColorFilter(UiKit.color(context, R.color.brand))
        background = UiKit.rippleRound(context, UiKit.color(context, R.color.tool_sel), 12f)
        setPadding(dp(9), dp(9), dp(5), dp(5))
        if (topLeft) rotation = 180f
        contentDescription = if (topLeft) "从左上角调整草稿纸大小" else "从右下角调整草稿纸大小"
        tooltipText = "拖动调整草稿纸大小"
        setOnTouchListener(ResizeDrag(topLeft))
    }

    private inner class ResizeDrag(private val topLeft: Boolean) : OnTouchListener {
        private var pointer = -1
        private var startX = 0f
        private var startY = 0f
        private var originX = 0f
        private var originY = 0f
        private var w = 0
        private var h = 0
        private var dragged = false

        override fun onTouch(handle: View, event: MotionEvent): Boolean {
            val host = parent as? ViewGroup ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointer = event.getPointerId(0)
                    startX = event.rawX
                    startY = event.rawY
                    originX = x
                    originY = y
                    w = width
                    h = height
                    dragged = false
                    handle.isPressed = true
                    host.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragged && pointer >= 0) place(originX, originY, w, h, host)
                    finish(handle)
                    return true
                }
                MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) != pointer) return true
                MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> Unit
                else -> return true
            }
            val i = event.findPointerIndex(pointer)
            if (i < 0) return true
            val dx = (event.getRawX(i) - startX).roundToInt()
            val dy = (event.getRawY(i) - startY).roundToInt()
            if (kotlin.math.abs(dx) + kotlin.math.abs(dy) >= dp(3)) dragged = true
            if (dragged) {
                val maxW = (if (topLeft) originX + w else host.width - originX).roundToInt()
                val maxH = (if (topLeft) originY + h else host.height - originY).roundToInt()
                val newW = maxOf(minWidthPx, if (topLeft) w - dx else w + dx).coerceAtMost(maxW)
                val newH = maxOf(minHeightPx, if (topLeft) h - dy else h + dy).coerceAtMost(maxH)
                cv.scratchResizeAnchor = if (topLeft) 1f else 0f
                place(if (topLeft) originX + w - newW else originX,
                    if (topLeft) originY + h - newH else originY, newW, newH, host)
            }
            if (event.actionMasked != MotionEvent.ACTION_MOVE) {
                if (dragged && (layoutParams.width != w || layoutParams.height != h)) {
                    val widthDp = layoutParams.width / density
                    val heightDp = layoutParams.height / density
                    preferred = widthDp to heightDp
                    Prefs.saveScratchSize(owner, widthDp, heightDp)
                }
                finish(handle)
            }
            return true
        }

        private fun finish(handle: View) {
            pointer = -1
            handle.isPressed = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
    }

    private fun place(left: Float, top: Float, w: Int, h: Int, host: View) {
        val lp = layoutParams
        val width = w.coerceIn(minOf(minWidthPx, host.width), host.width)
        val height = h.coerceIn(minOf(minHeightPx, host.height), host.height)
        if (lp.width != width || lp.height != height) {
            lp.width = width
            lp.height = height
            requestLayout()
        }
        move(left, top)
    }

    fun fit(primary: View) {
        val host = parent as? View ?: return
        if (host.width == 0 || host.height == 0) return
        val (widthDp, heightDp) = preferred ?: run {
            val w = (primary.width - dp(18)).coerceIn(minWidthPx, dp(560))
            val h = (primary.height - dp(18)).coerceIn(minHeightPx, dp(416))
            (w / density to h / density).also { preferred = it }
        }
        val w = minOf(host.width, (widthDp * density).roundToInt())
        val h = minOf(host.height, (heightDp * density).roundToInt())
        cv.scratchResizeAnchor = .5f
        if (placed) place(x, y, w, h, host) else {
            val start = primary.originIn(host)
            place(start.x + (primary.width - w) / 2, start.y + primary.height - h - dp(10), w, h, host)
            placed = true
        }
    }
}
