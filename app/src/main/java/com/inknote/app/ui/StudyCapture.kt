package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.App
import com.inknote.app.R
import com.inknote.app.data.Repo
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.OverlayView
import com.inknote.app.ink.PdfPages
import com.inknote.app.model.EntryType
import com.inknote.app.model.LibEntry
import com.inknote.app.model.Notebook
import com.inknote.app.model.newId
import org.json.JSONObject
import java.io.File
import java.util.WeakHashMap

internal object StudyCapture {
    private class Target(val solution:Boolean,val origin:String?=null,val local:Uri?=null,
                         val resume:Reading?=null,val insert:(Study.Card,JSONObject,Bitmap)->Unit)
    internal data class Reading(val doc:String,val title:String,val local:Uri?,val index:Int,
                                val position:InkCanvasView.ViewPosition?) {
        fun page(book:Notebook):Int {
            if(local==null && position!=null) {
                val moved=book.pages.indexOfFirst { it.id==position.pageId }
                if(moved>=0) return moved
            }
            return index.coerceIn(book.pages.indices)
        }
        fun anchor(book:Notebook,page:Int)=position?.takeIf { local!=null || it.pageId==book.pages[page].id }
            ?.copy(pageId=book.pages[page].id)
    }
    private val last=WeakHashMap<Activity,MutableMap<String?,Reading>>()
    private fun question(a:Activity,shelf:Study.Shelf)=Target(false) { card,ref,image ->
        WrongBooks.open(a,shelf,card.origin,card.key,capture=WrongBooks.Capture(card,ref,image))
    }

    fun chooseSolution(a:Activity,origin:String?,insert:(Bitmap)->Unit) {
        val docs=Repo.shelfEntries().filter { it.type==EntryType.NOTEBOOK }
            .sortedWith(compareByDescending<LibEntry> { it.id==origin }.thenByDescending { it.modified })
        chooseFile(a,docs,Target(true,origin) { _,_,image -> insert(image) })
    }

    fun solutionActions(a:Activity,origin:String?,insert:(Bitmap)->Unit):LinearLayout {
        val row=a.row()
        val resume=a.pill("") {}.apply {
            isSingleLine=true
            ellipsize=TextUtils.TruncateAt.MIDDLE
            setTextColor(UiKit.color(a,R.color.brand))
        }
        fun refresh() {
            val reading=last[a]?.get(origin)
            resume.visibility=if(reading==null) View.GONE else View.VISIBLE
            if(reading!=null) resume.text=a.getString(R.string.resume_solution,reading.title,reading.index+1)
        }
        fun accept(image:Bitmap) {
            refresh()
            insert(image)
        }
        val choose=a.pill("从文件摘录") { chooseSolution(a,origin,::accept) }.apply {
            setTextColor(UiKit.color(a,R.color.brand))
            background=UiKit.rippleRound(a,UiKit.color(a,R.color.tool_sel),12f)
        }
        row.addView(choose)
        row.addView(resume,LinearLayout.LayoutParams(0,-2,1f))
        resume.setOnClickListener {
            val reading=last[a]?.get(origin) ?: return@setOnClickListener
            val target=Target(true,origin,reading.local,reading) { _,_,image -> accept(image) }
            if(reading.local!=null) openLocal(a,target,reading.local)
            else {
                val entry=Repo.getActive(reading.doc)
                if(entry==null) {
                    last[a]?.remove(origin)
                    refresh()
                    a.notice("上次的答案册已移除，请重新选择文件")
                    chooseSolution(a,origin,::accept)
                } else open(a,target,entry)
            }
        }
        refresh()
        return row
    }

    fun choose(a:Activity,shelf:Study.Shelf,origin:String?) {
        val docs=shelf.documents
        if(origin!=null) {
            val book=docs.find { it.id==origin }
            if(book==null) a.notice("找不到这本错题本的原书，请先从回收站恢复")
            else open(a,question(a,shelf),book)
            return
        }
        chooseFile(a,docs,question(a,shelf))
    }

    private fun chooseFile(a:Activity,docs:List<LibEntry>,target:Target) {
        if(docs.isEmpty()) {
            if(target.solution && a is AppearanceActivity) selectLocalPdf(a,target)
            else a.notice("请先新建笔记或导入文件")
            return
        }
        a.prepare("正在读取文件列表…",{
            docs.map { doc ->
                val path=Repo.path(doc.parentId).joinToString(" / ") { it.name }
                val detail=listOf(DocumentPicker.typeName(doc),path).filter { it.isNotBlank() }.joinToString("  ·  ")
                doc to (doc.name+"\n"+detail)
            }
        }) { entries -> pickFile(a,target,entries) }
    }

    private fun pickFile(a:Activity,target:Target,docs:List<Pair<LibEntry,String>>) {
        var matches=docs
        fun rows()=StudyRows(a,matches.map { it.second },emptyList())
        val heading=if(target.solution) "选择解析所在的文件" else "选择要摘录的文件"
        val picker=AlertDialog.Builder(a).setTitle(heading).setAdapter(rows(),null)
            .setNegativeButton("取消",null)
        if(target.solution && a is AppearanceActivity)
            picker.setNeutralButton("打开本机 PDF") { _,_ -> selectLocalPdf(a,target) }
        val search=if(docs.size>8) EditText(a).apply {
            hint="搜索文件名或文件夹"
            textSize=15f
            isSingleLine=true
        } else null
        val noMatch=TextView(a).apply {
            text="未找到匹配的文件"
            gravity=Gravity.CENTER
            visibility=View.GONE
        }
        if(search!=null) picker.setCustomTitle(a.column().apply {
            isFocusableInTouchMode=true
            addView(TextView(a).apply { text=heading;textSize=18f;paint.isFakeBoldText=true })
            addView(search)
            addView(noMatch)
        })
        val dialog=picker.show()
        dialog.window?.setLayout(minOf(UiKit.dp(a,680f),(a.resources.displayMetrics.widthPixels*.94f).toInt()),-2)
        if(search!=null) dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        search?.doAfterTextChanged {
            val query=it.toString().trim()
            matches=docs.filter { it.second.contains(query,true) }
            noMatch.visibility=if(matches.isEmpty()) View.VISIBLE else View.GONE
            dialog.listView.adapter=rows()
        }
        dialog.listView.setOnItemClickListener { _,_,i,_ ->
            val selected=matches.getOrNull(i) ?: return@setOnItemClickListener
            dialog.dismiss()
            open(a,target,selected.first)
        }
    }

    private fun selectLocalPdf(a:AppearanceActivity,target:Target) {
        a.pickSolutionFile { uri ->
            openLocal(a,Target(true,target.origin,uri,insert=target.insert),uri)
        }
    }

    private fun openLocal(a:Activity,target:Target,uri:Uri) {
        openReader(a,target,"PDF 无法打开，请重新选择文件或检查是否加密") {
            val local=File.createTempFile("read_solution_",".pdf",a.cacheDir)
            try {
                checkNotNull(a.contentResolver.openInputStream(uri)).use { input ->
                    local.outputStream().use { output -> input.copyTo(output) }
                }
                val book=Repo.readPdfPages(newId(),local,Repo.displayName(a,uri) ?: "PDF 文档")
                book to PdfPages(local)
            } finally { local.delete() }
        }
    }

    private fun open(a:Activity,target:Target,doc:LibEntry) {
        openReader(a,target,"无法读取原书，请检查文件后重试") {
            val book=checkNotNull(Repo.loadNotebook(doc.id))
            check(book.pages.isNotEmpty())
            book to book.pdfFile?.let { PdfPages(File(Repo.notebookDir(doc.id),it)) }
        }
    }

    private fun openReader(a:Activity,target:Target,failure:String,load:()->Pair<Notebook,PdfPages?>) {
        val wait=AlertDialog.Builder(a).setMessage("正在打开文件…").show()
        App.bg {
            val source=runCatching(load)
            App.ui {
                if(a.isDestroyed || a.isFinishing || !wait.isShowing) {
                    source.getOrNull()?.second?.close()
                    return@ui
                }
                wait.dismiss()
                source.fold({ (book,pdf) -> reader(a,target,book,pdf) },{ a.notice(failure) })
            }
        }
    }

    internal fun reader(a:Activity,shelf:Study.Shelf,book:Notebook,pdf:PdfPages?) =
        reader(a,question(a,shelf),book,pdf)

    private fun reader(a:Activity,target:Target,book:Notebook,pdf:PdfPages?) {
        val dialog=Dialog(a,android.R.style.Theme_Material_Light_NoActionBar)
        val dir=Repo.notebookDir(book.id)
        val theme=Palette.current
        fun dp(n:Int)=UiKit.dp(a,n.toFloat())
        val content=LinearLayout(a).apply {
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(theme[R.color.bar])
        }
        ViewCompat.setOnApplyWindowInsetsListener(content) { v,insets ->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left,bars.top,bars.right,bars.bottom)
            insets
        }
        val frame=OverlayView(a)
        val cv=InkCanvasView(a).apply {
            readOnly=true
            cropCaptureMode=true
            displayWhite=theme.paper
            setFrameColor(theme[R.color.brand])
            overlay=frame
            val at=target.resume?.page(book) ?: book.lastPage
            setDocument(book,dir,pdf,at)
            restorePosition(target.resume?.anchor(book,at))
        }
        val prev=a.command("上一页") { cv.prevPage(false) }
        val next=a.command("下一页") { cv.nextPage(false) }
        val page=a.command("") {
            val input=EditText(a).apply {
                inputType=InputType.TYPE_CLASS_NUMBER
                setText(a.getString(R.string.capture_page_number,cv.currentPageIndex()+1))
                selectAll()
            }
            AlertDialog.Builder(a).setTitle("跳转到页码").setView(input)
                .setNegativeButton("取消",null).setPositiveButton("跳转") { _,_ ->
                    val n=input.text.toString().toIntOrNull()
                    if(n!=null && n in 1..book.pages.size) {
                        cv.scrollToPage(n-1)
                    } else a.notice("请输入有效页码")
                }.show()
        }
        fun update(i:Int) {
            page.text=a.getString(R.string.capture_page,i+1,book.pages.size)
            prev.isEnabled=cv.hasPrevPage()
            next.isEnabled=cv.hasNextPage()
            for(button in listOf(prev,next)) button.alpha=if(button.isEnabled) 1f else .35f
        }
        val title=TextView(a).apply {
            text=book.title
            textSize=17f
            setTextColor(theme[R.color.icon])
            paint.isFakeBoldText=true
            ellipsize=TextUtils.TruncateAt.END
            maxLines=1
            gravity=Gravity.CENTER
        }
        lateinit var join:TextView
        lateinit var continuation:CropContinuation
        fun refreshCropStatus() = continuation.showStatus(cv,title,join,book.title)
        continuation=CropContinuation { refreshCropStatus() }
        join=a.command("") { continuation.toggle(cv,a::notice) }
        refreshCropStatus()
        cv.listener=object:InkCanvasView.Listener {
            override fun onPageInfo(current:Int,total:Int)=update(current)
            override fun hasSavedCrop()=continuation.current!=null
            override fun onCropStatusChanged(status:InkCanvasView.CropStatus?)=refreshCropStatus()
            override fun cropDestinationError(pageIndex:Int)=continuation.error(cv,pageIndex)
            override fun onCropRegions(regions:List<Pair<Int,RectF>>) = continuation.accept(cv,regions) { selections ->
                val captured=ExcerptRegions.capture(cv,selections) ?: return@accept false
                val numbers=selections.joinToString("、") { (it.first+1).toString() }
                val name=book.title+" · 第 "+numbers+" 页"
                val ref=captured.source(book.id)
                val draft=Study.Card(book.id,ref.getString("page"),newId(),name,JSONObject().put("origin",book.id),book.id,null)
                ExcerptPreview.show(a,draft,Study.Kind.WRONG,{ captured.render(dir,pdf) },
                    solution=target.solution,reselectLabel=when {
                        continuation.current!=null -> "重选第二段"
                        selections.size>1 -> "调整选框"
                        else -> "重新选择"
                    }) { card,image ->
                    if(!dialog.isShowing) { image.recycle();return@show }
                    if(target.solution) last.getOrPut(a) { mutableMapOf() }[target.origin]=
                        Reading(book.id,book.title,target.local,cv.currentPageIndex(),cv.viewPosition())
                    dialog.dismiss()
                    target.insert(card,ref,image)
                }
                true
            }
        }
        update(cv.currentPageIndex())
        content.addView(a.row().apply {
            setPadding(dp(8),0,dp(12),0)
            addView(a.command("取消") { dialog.dismiss() })
            addView(title,LinearLayout.LayoutParams(0,-2,1f))
            if(book.pages.size>1) addView(join)
            addView(a.command(if(target.solution) "预览解析" else "预览错题") { cv.previewCropCapture(a::notice) }.apply {
                setTextColor(theme[R.color.brand])
                background=UiKit.rippleRound(a,theme[R.color.tool_sel],14f)
            })
        },-1,dp(56))
        content.addView(FrameLayout(a).apply {
            addView(cv,-1,-1)
            addView(frame,-1,-1)
        },LinearLayout.LayoutParams(-1,0,1f))
        content.addView(a.row().apply {
            gravity=Gravity.CENTER
            if(a.resources.configuration.screenWidthDp>=560 || book.pages.size==1) addView(TextView(a).apply {
                text=when {
                    book.pages.size>1 -> "跨页自动拼接，拖到边缘可滚动，双指缩放"
                    target.solution -> "单指框选解析，双指移动或缩放"
                    else -> "单指框选题目，双指移动或缩放"
                }
                textSize=13f
                setTextColor(theme[R.color.icon_dim])
                setPadding(dp(8),0,dp(16),0)
            })
            if(book.pages.size>1) { addView(prev);addView(page);addView(next) }
        },-1,dp(48))
        dialog.setContentView(content)
        dialog.setOnDismissListener { cv.listener=null;pdf?.close() }
        dialog.show()
        dialog.window?.setLayout(-1,-1)
    }
}
