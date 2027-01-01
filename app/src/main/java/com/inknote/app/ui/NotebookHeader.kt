package com.inknote.app.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.inknote.app.R

internal enum class NotebookMenu(val label: String) {
    FILE("文件"), INSERT("插入"), PAGE("页面"), READ("阅读"), STUDY("学习")
}

internal class NotebookHeader(
    ctx: Context,
    back: () -> Unit,
    open: () -> Unit,
    rename: () -> Unit,
    sync: () -> Unit,
    menu: (NotebookMenu, View) -> Unit,
    split: (View) -> Unit,
    scratch: () -> Unit,
    textTool: (View) -> Unit,
    excerpt: () -> Unit,
    input: () -> Unit,
    fold: () -> Unit,
    settings: () -> Unit,
    undo: () -> Unit,
    redo: () -> Unit,
) : ViewGroup(ctx) {
    private fun dp(v: Int) = UiKit.dp(context,v.toFloat())
    private fun group() = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val identity = group()
    private val actions = group()
    private val controls = group()
    private val track = HorizontalScrollView(ctx).apply {
        isHorizontalScrollBarEnabled = false
        addView(actions)
    }
    private fun icon(id:Int, desc:String, click:(View)->Unit) =
        UiKit.iconBtn(context,id,desc,42f,10f,click)
    private val menus = NotebookMenu.entries.map { group ->
        val icon = when(group) {
            NotebookMenu.FILE -> R.drawable.ic_header_folder
            NotebookMenu.INSERT -> R.drawable.ic_header_add
            NotebookMenu.PAGE -> R.drawable.ic_note_pages
            NotebookMenu.READ -> R.drawable.ic_note_read
            NotebookMenu.STUDY -> R.drawable.ic_note_study
        }
        icon(icon,group.label) { menu(group,it) }
    }
    private val splitButton = icon(R.drawable.ic_note_split,"分屏",split)
    private val paperPad = icon(R.drawable.ic_header_pad,"草稿纸") { scratch() }
    private val type = icon(R.drawable.ic_note_type,"添加文字",textTool)
    val inputMode = icon(R.drawable.ic_note_stylus,"书写方式") { input() }
    private val crop = icon(R.drawable.ic_note_clip,"摘录") { excerpt() }
    val title = ctx.command("") { rename() }.apply {
        textSize=16f
        paint.isFakeBoldText=true
        ellipsize=TextUtils.TruncateAt.END
        tooltipText="重命名笔记"
        gravity=Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(dp(4),0,dp(3),0)
    }
    val status = icon(R.drawable.ic_sync,"编辑时同步设置") { sync() }.apply { visibility=GONE }
    var syncState: CharSequence = ""
        set(value) {
            field = value
            status.tooltipText = value
            status.contentDescription = "编辑时同步设置 · $value"
            status.imageTintList = ColorStateList.valueOf(UiKit.color(context, when(value) {
                "已同步" -> R.color.brand
                "未同步", "有副本" -> R.color.danger
                else -> R.color.icon_dim
            }))
        }
    private val backButton=icon(R.drawable.ic_back,"返回书架") { back() }
    private val openNotebook=icon(R.drawable.ic_note_tabs,"打开或新建笔记") { open() }
    private val undoSmall=icon(R.drawable.ic_undo,"撤销") { undo() }
    private val redoSmall=icon(R.drawable.ic_redo,"重做") { redo() }
    private val rack=icon(R.drawable.ic_note_rack,"收起笔栏") { fold() }
    private var folded=false
    private var dock = 0
    private var stacked=false
    private var gutter=0
    private val historyLine = UiKit.dividerV(ctx,22f)

    init {
        setBackgroundColor(UiKit.color(ctx,R.color.bar))
        listOf(backButton,title,openNotebook,status).forEach(identity::addView)
        listOf(undoSmall,redoSmall,historyLine).forEach(actions::addView)
        fun cluster(vararg buttons: ImageButton) {
            buttons.forEach(actions::addView)
            actions.addView(UiKit.dividerV(ctx,22f))
        }
        cluster(menus[NotebookMenu.FILE.ordinal],menus[NotebookMenu.PAGE.ordinal])
        cluster(menus[NotebookMenu.INSERT.ordinal],type)
        cluster(menus[NotebookMenu.READ.ordinal],menus[NotebookMenu.STUDY.ordinal])
        cluster(splitButton,paperPad)
        actions.addView(crop)
        actions.addView(inputMode)
        controls.addView(rack)
        controls.addView(icon(R.drawable.ic_settings,"设置") { settings() })
        addView(identity)
        addView(track)
        addView(controls)
    }

    private fun tint(button: ImageButton, selected:Boolean) {
        button.isSelected=selected
        button.imageTintList=ColorStateList.valueOf(UiKit.color(context,if(selected) R.color.brand else R.color.icon))
        button.background=UiKit.rippleRound(context,if(selected) UiKit.color(context,R.color.tool_sel) else Color.TRANSPARENT,12f)
    }
    fun setFolded(hide:Boolean, layout:Int = dock) {
        folded=hide
        dock=layout
        rack.contentDescription=if(hide) "展开笔栏" else "收起笔栏"
        rack.tooltipText=rack.contentDescription
        rack.rotation=if(hide) 180f else 0f
        tint(rack,!hide)
        requestLayout()
    }
    fun history(canUndo:Boolean,canRedo:Boolean) {
        undoSmall.isEnabled=canUndo; undoSmall.alpha=if(canUndo) 1f else .32f
        redoSmall.isEnabled=canRedo; redoSmall.alpha=if(canRedo) 1f else .32f
    }
    fun returnToStudy(wrong:Boolean) {
        backButton.contentDescription=if(wrong) "返回错题本主页" else "返回书架"
        backButton.tooltipText=backButton.contentDescription
    }
    fun document(isInfinite:Boolean) {
        menus[NotebookMenu.STUDY.ordinal].visibility=if(isInfinite) GONE else VISIBLE
    }
    fun updateSplit(on:Boolean) = tint(splitButton,on)
    fun updateScratch(open:Boolean) {
        tint(paperPad,open)
        paperPad.tooltipText = if (open) "关闭草稿纸" else "打开草稿纸"
    }
    fun updateCrop(on:Boolean) = tint(crop,on)
    fun editingText(on:Boolean) = tint(type,on)

    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val width=MeasureSpec.getSize(widthMeasureSpec)
        val room=width-2*dp(6)
        val free=MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED)
        val history=folded || dock>=2 || width<dp(560)
        undoSmall.visibility=if(history) VISIBLE else GONE
        redoSmall.visibility=undoSmall.visibility
        gutter=dp(if(width>=dp(960)) 32 else 16)
        val count=(0 until actions.childCount).count {
            actions.getChildAt(it) is ImageButton && actions.getChildAt(it).visibility==VISIBLE
        }
        val lines = width >= dp(440)
        val lineSpace = if (lines) (if (history) 5 else 4) * (dp(1)+2*dp(6)) else 0
        val size = minOf(dp(if(width >= dp(1130)) 50 else 42), (room-lineSpace)/count-2*dp(2)).coerceAtLeast(dp(20))
        for (i in 0 until actions.childCount) {
            val button=actions.getChildAt(i)
            if (button !is ImageButton) {
                button.visibility = if (lines && (button !== historyLine || history)) VISIBLE else GONE
                continue
            }
            if(button.layoutParams.width!=size) {
                button.layoutParams.width=size
                val pad=((size-dp(22))/2).coerceAtLeast(0)
                button.setPadding(pad,dp(10),pad,dp(10))
                button.forceLayout()
            }
        }
        controls.measure(free,free)
        actions.forceLayout()
        actions.measure(free,free)
        val tail=controls.measuredWidth
        val chrome=dp(46)*(if(status.visibility==VISIBLE) 3 else 2)
        val budget=room-tail-chrome-actions.measuredWidth-2*gutter-dp(6)
        stacked=budget<dp(122)
        val cap=(if(stacked) room-tail-chrome-dp(4) else budget).coerceIn(dp(25),dp(340))
        if(title.maxWidth!=cap) title.maxWidth=cap
        identity.measure(MeasureSpec.makeMeasureSpec((room-tail).coerceAtLeast(1),MeasureSpec.AT_MOST),free)
        if (room-tail-identity.measuredWidth-2*gutter < actions.measuredWidth) stacked = true
        val limit=if(stacked) room else room-tail-identity.measuredWidth-2*gutter
        track.measure(MeasureSpec.makeMeasureSpec(minOf(actions.measuredWidth,limit.coerceAtLeast(1)),MeasureSpec.EXACTLY),free)
        val top=maxOf(identity.measuredHeight,controls.measuredHeight)
        val h=if(stacked) top+track.measuredHeight else maxOf(top,track.measuredHeight)
        setMeasuredDimension(width,resolveSize(h+dp(6),heightMeasureSpec))
    }
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int) {
        val headH=height-dp(6)-if(stacked) track.measuredHeight else 0
        fun place(v:View,x:Int,y:Int) = v.layout(x,y,x+v.measuredWidth,y+v.measuredHeight)
        place(identity,dp(6),dp(3)+(headH-identity.measuredHeight)/2)
        place(controls,width-dp(6)-controls.measuredWidth,dp(3)+(headH-controls.measuredHeight)/2)
        val x=if(stacked) (width-track.measuredWidth)/2 else controls.left-track.measuredWidth-gutter
        place(track,x,if(stacked) dp(3)+headH else (height-track.measuredHeight)/2)
    }
}
