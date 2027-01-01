package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.*
import android.util.Base64
import android.view.*
import android.widget.*
import com.inknote.app.Prefs
import com.inknote.app.R
import com.inknote.app.data.*
import com.inknote.app.ink.*
import com.inknote.app.model.*
import java.io.File

internal object SolutionSheet {
    const val LAYER="wrongSolution"

    fun drawing(sheet:Page):Page = Page(template=Template.BLANK).apply {
        for(item in sheet.items) if(item.layer==LAYER)
            items.add(item.transformed(Matrix()).apply { layer="base" })
        height=maxOf(height,(items.maxOfOrNull { it.bounds.bottom } ?: 0f)+36f)
    }

    fun preview(sheet:Page,dir:File):Bitmap? {
        return render(drawing(sheet),dir)
    }

    private fun render(drawing:Page,dir:File):Bitmap? {
        if(drawing.items.isEmpty()) return null
        val rect=RectF()
        for(item in drawing.items) {
            if(item is TextItem) PageRenderer.layoutText(item)
            rect.union(item.bounds)
        }
        rect.inset(-12f,-12f)
        return Exporter.renderCroppedRegion(drawing,rect,dir,null)
    }

    private const val BACK="backPage"
    fun hasBack(card:Study.Card)=card.data.optString(BACK).isNotEmpty()
    private fun loadBack(card:Study.Card,dir:File):Page {
        val raw=card.data.optString(BACK)
        if(raw.isEmpty()) return Page(template=Template.BLANK)
        val bytes=Base64.decode(raw,Base64.NO_WRAP)
        val page=NotebookSerializer.read("back",bytes.inputStream()).pages.single()
        val photos=page.items.filterIsInstance<ImageItem>()
        if(photos.isNotEmpty()) {
            for(item in photos) {
                val ref=Knowledge.meta(item.meta)
                val matches=card.clipFiles[ref.optString("clip")].orEmpty()
                val original=matches[ref.optString("book")] ?: matches.values.singleOrNull()
                val file=File(dir,item.fileName)
                require(item.fileName.matches(Regex("solution_[a-f0-9]{16}\\.png")))
                if(original?.isFile==true && !file.exists()) Versions.linkOrCopy(original,file)
                if(ImageCache.get(file)==null) page.notes="有摘录已移除，可在编辑背面时替换空框"
            }
        }
        return page
    }

    fun cardPreview(a:Activity,card:Study.Card):Bitmap? {
        if(!hasBack(card)) return Study.solution(card)
        val dir=File(a.cacheDir,"back_"+newId())
        check(dir.mkdir())
        return try {
            val page=loadBack(card,dir)
            for ((i,item) in page.items.withIndex()) if(item is ImageItem && !File(dir,item.fileName).exists()) {
                page.items[i]=TextItem("原摘录已移除",item.bounds.left,item.bounds.top,
                    item.bounds.width().coerceAtLeast(90f),13f,0xff6a7575.toInt())
            }
            render(page,dir)
        } finally { dir.deleteRecursively() }
    }

    fun editBack(a:Activity,card:Study.Card,changed:()->Unit) {
        val dir=File(a.cacheDir,"back_"+newId())
        a.prepare("正在打开背面…",{
            check(dir.mkdir())
            try { loadBack(card,dir) } catch(e:Exception) { dir.deleteRecursively();throw e }
        }) { page ->
            if(page.notes.isNotEmpty()) a.notice(page.notes)
            present(a,"编辑卡片背面",card.data.optString("answer"),page,dir,cardBack=true) { edited,done ->
                a.prepare("正在保存卡片…",{
                    val bytes=NotebookSerializer.write(Notebook(newId(),"背面",arrayListOf(edited)))
                    check(bytes.size<8*1024*1024) { "背面笔迹过多，请分到另一张卡片" }
                    if (edited.items.isEmpty()) "" else Base64.encodeToString(bytes,Base64.NO_WRAP)
                }) { encoded ->
                    Study.save(a,card,Study.Kind.REVIEW,change={ it.put(BACK,encoded) }) {
                        done()
                        changed()
                    }
                }
            }
        }
    }

    fun open(a:EditorActivity,book:Notebook,sheet:Page,owner:InkCanvasView) {
        val key=WrongBooks.key(sheet,book.id) ?: return
        val state=Knowledge.meta(sheet.layerState)
        val origin=state.optString("wrongSource")
        val dir=Repo.notebookDir(book.id)
        val original=drawing(sheet)
        val stage=File(a.cacheDir,"solution_"+newId())
        a.prepare("正在打开解析…",{
            val record=Study.questionRecord(state,origin,key)
            val answer=record?.optString("answer") ?: state.optString("answerText")
            val reason=record?.optString("reason") ?: state.optString("answerReason")
            val text=listOf(answer,reason).filter { it.isNotBlank() }.joinToString("\n")
            check(stage.mkdir())
            try {
                for(item in original.items.filterIsInstance<ImageItem>()) {
                    val name=item.fileName
                    require(name==File(name).name)
                    val target=File(stage,name)
                    if(!target.exists()) Versions.linkOrCopy(File(dir,name),target)
                    ImageCache.get(target)
                }
                text
            } catch(e:Exception) { stage.deleteRecursively();throw e }
        }) { text ->
            if (owner.notebook!==book || sheet !in book.pages) {
                stage.deleteRecursively()
                return@prepare
            }
            val number=book.pages.indexOf(sheet)+1
            present(a,"第 $number 题 · 解析",text,original,stage,origin=origin,question=sheet) { page,done ->
                a.prepare("正在保存解析…",{
                    for(item in page.items.filterIsInstance<ImageItem>()) {
                        val target=File(dir,item.fileName)
                        if (!target.isFile) Versions.linkOrCopy(File(stage,item.fileName),target)
                    }
                }) {
                    if(owner.notebook!==book || !owner.replaceHiddenLayer(sheet,LAYER,page.items)) {
                        a.notice("页面已变化，请重新打开")
                    } else if(a.saveStudyBook(book)) done()
                }
            }
        }
    }

    private fun present(a:Activity,title:String,explanation:String,page:Page,dir:File,cardBack:Boolean=false,origin:String?=null,
                        question:Page?=null,
                        save:(Page,()->Unit)->Unit) {
        val cv=InkCanvasView(a).apply {
            overlay=OverlayView(a)
            strokeColor[0]=0xff163857.toInt()
            strokeWidth[0]=1.4f
            setDocument(Notebook(newId(),title,arrayListOf(page)),dir,null)
        }
        val content=a.column()
        val header=a.row()
        header.addView(TextView(a).apply {
            this.text=title
            maxLines=1
            ellipsize=android.text.TextUtils.TruncateAt.END
            textSize=18f
            paint.isFakeBoldText=true
            setTextColor(UiKit.color(a,R.color.icon))
        },LinearLayout.LayoutParams(0,-2,1f))
        val action=a.pill("编辑解析") {}
        header.addView(action)
        val close=a.pill(if(cardBack) "返回卡片" else "返回练习") {}
        header.addView(close)
        content.addView(header)
        val summary=TextView(a).apply {
            this.text=explanation
            setTextIsSelectable(true)
            textSize=16f
            setTextColor(UiKit.color(a,R.color.icon))
            setPadding(16,12,16,12)
            maxLines=4
            movementMethod=android.text.method.ScrollingMovementMethod()
            visibility=if(explanation.isBlank()) View.GONE else View.VISIBLE
        }
        content.addView(summary)
        val tools=a.row()
        val track=HorizontalScrollView(a).apply { addView(tools);isHorizontalScrollBarEnabled=false }
        content.addView(track)
        val stage=FrameLayout(a)
        stage.addView(cv,FrameLayout.LayoutParams(-1,-1))
        stage.addView(cv.overlay,FrameLayout.LayoutParams(-1,-1))
        content.addView(stage,LinearLayout.LayoutParams(-1,0,1f))
        val tip=TextView(a).apply { textSize=13f;setTextColor(UiKit.color(a,R.color.icon_dim)) }
        content.addView(tip)
        val dialog=AlertDialog.Builder(a).setView(content).setCancelable(false).show()
        val dm=a.resources.displayMetrics
        dialog.window?.setLayout((dm.widthPixels*.94f).toInt(),(dm.heightPixels*.9f).toInt())
        dialog.setOnDismissListener { dir.deleteRecursively() }
        var editing=false
        var dirty=false
        val buttons=linkedMapOf<Tool,TextView>()
        fun select(tool:Tool) {
            cv.tool=tool
            for((kind,button) in buttons) {
                button.isSelected=tool.sheetButton==kind
                button.setTextColor(UiKit.color(a,if(button.isSelected) R.color.bar else R.color.icon))
                button.background=UiKit.rippleRound(a,UiKit.color(a,if(button.isSelected) R.color.brand else R.color.bar),12f)
            }
        }
        fun edit(on:Boolean) {
            editing=on
            cv.readOnly=!on
            action.text=if(cardBack) "保存背面" else if(on) "保存解析" else "编辑解析"
            action.setTextColor(UiKit.color(a,R.color.brand))
            action.paint.isFakeBoldText=true
            track.visibility=if(on) View.VISIBLE else View.GONE
            select(if(on) Tool.PEN else Tool.HAND)
            tip.text=when {
                !on -> "点「从文件摘录」追加解析，返回练习后解析自动隐藏。"
                cardBack -> "可手写、点文字输入，或从已有摘录插入图片。"
                else -> "点「从文件摘录」框选答案，可用套索移动或缩放，完成后点「保存解析」。"
            }
        }
        if(!cardBack) {
            val actions=StudyCapture.solutionActions(a,origin) { image ->
                if(!dialog.isShowing) { image.recycle();return@solutionActions }
                val w=image.width
                val h=image.height
                a.prepare("正在插入解析…",{
                    val file=File(dir,"solution_"+newId()+".png")
                    try {
                        file.outputStream().use { Exporter.writePng(image,it) }
                        checkNotNull(ImageCache.get(file)) { "无法读取解析图片，请重新摘录" }
                        file.name
                    } finally { image.recycle() }
                }) { name ->
                    if(dialog.isShowing) {
                        if(!editing) edit(true)
                        if(!cv.appendSheetImage(name,w,h)) a.notice("插入失败，请重新选择解析")
                    }
                }
            }
            if(question!=null) actions.addView(a.pill("查看原文") { ReviewSource.question(a,question) },0)
            content.addView(actions,1)
            val taps=GestureDetector(a,object:GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e:MotionEvent)=true
                override fun onDoubleTap(e:MotionEvent):Boolean { cv.zoomToFit(); return true }
            })
            cv.setOnTouchListener { _,event -> if(!editing) taps.onTouchEvent(event);false }
        }
        tools.addView(a.pill("从摘录插入") {
            a.prepare("正在读取摘录…",{ Study.scan(Study.Kind.WRONG,pickingAnswer=true).excerpts }) { clips ->
                Study.pickExcerpt(a,if(cardBack) "选择背面摘录" else "选择解析摘录",clips) { clip ->
                    a.prepare("正在插入解析…",{
                        val file=File(dir,"solution_"+newId()+".png")
                        val bitmap=checkNotNull(Study.picture(clip,false,true)) { "原摘录已移动或删除" }
                        try {
                            file.outputStream().use { Exporter.writePng(bitmap,it) }
                            ImageCache.get(file)
                            Triple(file.name,bitmap.width,bitmap.height)
                        } finally { bitmap.recycle() }
                    }) { (name,w,h) ->
                        val ref=if(cardBack) org.json.JSONObject().put("clip",clip.item).put("book",clip.book).toString() else ""
                        if(dialog.isShowing) {
                            if(cardBack) cv.insertImage(name,w,h,ref) else cv.appendSheetImage(name,w,h)
                        }
                    }
                }
            }
        })
        for((tool,label) in listOf(Tool.PEN to "手写",Tool.TEXT to "文字",Tool.ERASER to "橡皮",Tool.LASSO to "套索"))
            buttons[tool]=a.sheetToolButton(tool,label,::select).also(tools::addView)
        tools.addView(a.pill("撤销") { cv.undoAction() })
        tools.addView(a.pill("重做") { cv.redoAction() })
        tools.addView(a.pill("删除选中") { cv.deleteSelection() })
        tools.addView(a.pill("清空") { cv.clearPage(0) })
        val input=a.pill("") {}
        fun mode() { input.text=if(cv.stylusOnlyOverride ?: Prefs.stylusOnly) "仅手写笔" else "手指与笔" }
        mode()
        input.setOnClickListener { cv.stylusOnlyOverride=!(cv.stylusOnlyOverride ?: Prefs.stylusOnly);mode() }
        tools.addView(input)
        cv.listener=object:InkCanvasView.Listener {
            override fun onContentChanged() { dirty=true }
            override fun onToolChanged(tool:Tool) { select(tool) }
            override fun onTextRequest(pageIndex:Int,existing:TextItem?,x:Float,y:Float) {
                if(!editing) return
                val field=EditText(a).apply { hint="填写解析";setText(existing?.text);setSelection(this.text.length) }
                AlertDialog.Builder(a).setTitle("文字解析").setView(field).setPositiveButton("确定") { _,_->
                    val v=field.text.toString()
                    val left=x.coerceIn(0f,page.width-60f)
                    val item=if(v.isBlank()) null else existing?.with(text=v) ?:
                        TextItem(v,left,y.coerceIn(0f,page.height-26f),page.width-left-10f,16f,0xff163857.toInt())
                    cv.putText(0,existing,item)
                }.setNegativeButton("取消",null).show()
                field.requestFocus()
            }
        }
        fun store() {
            if(cv.inputInProgress) return
            cv.clearSelection()
            save(page.snapshotCopy()) { dialog.dismiss() }
        }
        fun leave() {
            if(!dirty) dialog.dismiss()
            else AlertDialog.Builder(a).setMessage(if(cardBack) "保存卡片背面？" else "保存这道题的解析？")
                .setPositiveButton("保存") { _,_->store() }
                .setNeutralButton("放弃修改") { _,_->dialog.dismiss() }
                .setNegativeButton("继续编辑",null).show()
        }
        action.setOnClickListener { if(editing) store() else edit(true) }
        close.setOnClickListener { leave() }
        dialog.setOnKeyListener { _,code,event ->
            if(code!=KeyEvent.KEYCODE_BACK) false
            else { if(event.action==KeyEvent.ACTION_UP) leave();true }
        }
        edit(cardBack || explanation.isBlank() && page.items.isEmpty())
    }
}
