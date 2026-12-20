package com.inknote.app.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.util.AtomicFile
import android.view.*
import android.widget.*
import com.inknote.app.App
import com.inknote.app.R
import com.inknote.app.data.NotebookSerializer
import com.inknote.app.data.scratchFile
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.OverlayView
import com.inknote.app.ink.Tool
import com.inknote.app.model.*

/** A movable, local scratch sheet. It never replaces a pane or enters the library/sync queue. */
@SuppressLint("ClickableViewAccessibility")
internal class ScratchPad(ctx: Context, val owner: String) : LinearLayout(ctx) {
    private val file = AtomicFile(scratchFile(ctx,owner))
    private val book = if (file.baseFile.exists() || java.io.File(file.baseFile.path+".bak").exists()) file.openRead().use { NotebookSerializer.read(owner,it) }
        else Notebook(owner,"草稿纸", arrayListOf(Page(template=Template.DOTTED, width=600f,height=480f,isInfinite=true)))
    private val cv = InkCanvasView(ctx)
    private fun dp(size:Int)=UiKit.dp(context,size.toFloat())
    private var revision = 0L
    @Volatile private var saved = 0L
    private val saveLater = Runnable {
        val version = revision
        if (version > saved) {
            val snap = snapshot()
            App.saveBg {
                if (!write(snap, version)) App.ui {
                    if (isAttachedToWindow && version > saved) showSaveError()
                }
            }
        }
    }
    private var placed = false
    private val saveLabel = ctx.command("草稿纸") {}
    init {
        orientation=VERTICAL
        isClickable=true
        setPadding(dp(2),dp(2),dp(2),dp(2))
        background=UiKit.roundBg(UiKit.color(ctx,R.color.bar),dp(13).toFloat(),UiKit.color(ctx,R.color.bar_line),dp(1))
        elevation=dp(9).toFloat()
        clipToOutline=true
        val row=LinearLayout(ctx).apply { gravity=Gravity.CENTER_VERTICAL }
        addView(row,LayoutParams(-1,dp(43)))
        saveLabel.apply {
            textSize=13f
            setTextColor(UiKit.color(ctx,R.color.brand))
            setPadding(dp(2),0,0,0)
            contentDescription="草稿纸，拖动标题移动"
            tooltipText="拖动标题可移动，草稿仅保存在此设备"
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
        fun button(icon:Int,name:String,run:()->Unit) = UiKit.iconBtn(ctx,icon,name,36f,9f){run()}.also(row::addView)
        val pen=button(R.drawable.ic_pen,"草稿笔"){}
        val erase=button(R.drawable.ic_eraser,"草稿橡皮"){}
        val undo=button(R.drawable.ic_undo,"撤销草稿"){cv.undoAction()}
        val redo=button(R.drawable.ic_redo,"重做草稿"){cv.redoAction()}
        button(R.drawable.ic_delete,"清空草稿"){ cv.clearPage(0) }
        button(R.drawable.ic_close,"收起草稿纸"){ collapse() }
        fun select(tool:Tool) {
            cv.tool=tool
            for ((button,kind) in listOf(pen to Tool.PEN,erase to Tool.ERASER)) {
                val on=kind==tool
                button.isSelected=on
                button.background=UiKit.rippleRound(ctx,if (on) UiKit.color(ctx,R.color.tool_sel) else Color.TRANSPARENT,18f)
                button.setColorFilter(UiKit.color(ctx,if(on) R.color.brand else R.color.icon))
            }
        }
        pen.setOnClickListener{ select(Tool.PEN) }
        erase.setOnClickListener{ select(Tool.ERASER) }
        select(Tool.PEN)
        val stage=FrameLayout(ctx)
        addView(stage,LayoutParams(-1,0,1f))
        val overlay=OverlayView(ctx)
        cv.displayWhite=Palette.current.paper
        cv.overlay=overlay
        stage.addView(cv,FrameLayout.LayoutParams(-1,-1))
        stage.addView(overlay,FrameLayout.LayoutParams(-1,-1))
        cv.listener=object:InkCanvasView.Listener {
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

    private fun snapshot() = Notebook(book.id, book.title, ArrayList(cv.snapshotPages()))

    private fun write(snap: Notebook, version: Long): Boolean {
        return try {
            val bytes = NotebookSerializer.write(snap)
            synchronized(file) {
                // A synchronous close may have overtaken this queued save.
                if (version <= saved) return true
                val out = file.startWrite()
                try { out.write(bytes); file.finishWrite(out) }
                catch (e: Exception) { file.failWrite(out); throw e }
                saved = version
            }
            true
        } catch (e: Exception) {
            android.util.Log.w("InkNote", "草稿保存失败", e)
            false
        }
    }

    private fun showSaveError() {
        Toast.makeText(context, "草稿保存失败，请暂时保留窗口", Toast.LENGTH_SHORT).show()
    }

    fun save(): Boolean {
        removeCallbacks(saveLater)
        if (revision <= saved || write(snapshot(), revision)) return true
        showSaveError()
        return false
    }
    fun collapse(){ if(save()) visibility=GONE }
    private fun move(tx:Float,ty:Float){
        val host=parent as? View ?: return
        x=tx.coerceIn(0f,(host.width-layoutParams.width).coerceAtLeast(0).toFloat())
        y=ty.coerceIn(0f,(host.height-layoutParams.height).coerceAtLeast(0).toFloat())
    }
    fun fit(primary:View){
        val host=parent as? View ?: return
        if(host.width==0 || host.height==0) return
        val start=primary.originIn(host)
        val w=minOf(host.width, (primary.width-dp(18)).coerceIn(dp(300),dp(560)))
        val h=minOf(host.height, (primary.height-dp(18)).coerceIn(dp(175),dp(416)))
        layoutParams=FrameLayout.LayoutParams(w,h)
        if(placed) move(x,y) else {
            move(start.x+(primary.width-w)/2,start.y+primary.height-h-dp(10))
            placed=true
        }
    }
}
