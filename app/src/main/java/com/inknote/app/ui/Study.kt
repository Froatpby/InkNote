package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.widget.*
import com.inknote.app.App
import com.inknote.app.data.*
import com.inknote.app.ink.PdfPages
import com.inknote.app.model.*
import org.json.JSONObject
import java.io.File

/** Review data is attached to a selected item and follows it to the other device. */
internal object Study {
    internal data class Card(val book:String, val page:String, val item:String, val title:String,
                             val data:JSONObject, val origin:String, val preview:File?) {
        var workbook:String?=null
        // Shared by a review session so turning a card over never rescans the library.
        var clipFiles:Map<String,Map<String,File>> = emptyMap()
        val key get() = if (item.startsWith("legacy_")) "$page/$item" else item
    }
    internal class Shelf {
        val generation = Repo.libraryGeneration.get()
        val documents = mutableListOf<LibEntry>()
        val cards = mutableListOf<Card>()
        val excerpts = mutableListOf<Card>()
        val pageCounts = mutableMapOf<String,Int>()
        val workbooks = linkedMapOf<String,String>()
    }
    enum class Kind(val key:String,val label:String) {
        REVIEW("reviewCard","复习卡片"), WRONG("wrongQuestion","错题本")
    }

    // A 1.3 record had only one question. Do not duplicate a marked mistake in today's reviews.
    private val legacy = listOf("question","answer","reason","mistake","due","interval")
    private fun legacyKind(meta: JSONObject): Kind? = when {
        !meta.has("question") -> null
        meta.optBoolean("mistake") -> Kind.WRONG
        else -> Kind.REVIEW
    }
    fun record(meta: JSONObject, kind: Kind): JSONObject? {
        meta.optJSONObject(kind.key)?.let { return JSONObject(it.toString()) }
        if (legacyKind(meta) != kind) return null
        return JSONObject().apply { for (key in legacy) if (meta.has(key)) put(key,meta.get(key)) }
    }
    fun update(meta: JSONObject, kind: Kind, data: JSONObject?): String {
        val next=JSONObject(meta.toString())
        if (legacyKind(next) == kind) legacy.forEach { next.remove(it) }
        if (data == null) next.remove(kind.key) else next.put(kind.key,data)
        return next.toString()
    }

    fun edit(a:Activity,meta:JSONObject,kind:Kind,initial:String,save:(String,Boolean)->Unit) {
        val existing=record(meta,kind)
        val data=existing ?: JSONObject()
        val wrong=kind == Kind.WRONG
        val layout=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL;setPadding(34,0,34,0) }
        fun field(h:String,value:String)=EditText(a).apply { hint=h;setText(value);layout.addView(this) }
        val q=field(if(wrong) "题目" else "卡片标题",data.optString("question",initial))
        val answer=field(if(wrong) "正确答案与解析（选填）" else "核对时显示的提示或解析（选填）",data.optString("answer"))
        val reason=if(wrong) field("错因与 #知识点",data.optString("reason")) else null
        fun finish(start: Boolean) {
            data.put("question",q.text.toString().ifBlank {initial}).put("answer",answer.text.toString())
            if (reason!=null) data.put("reason",reason.text.toString())
            else if (!data.has("due")) data.put("due",0L)
            save(update(meta,kind,data),start)
        }
        val d=AlertDialog.Builder(a).setTitle(if(wrong) "错题本 · 记录错题" else "复习卡片")
            .setView(ScrollView(a).apply { addView(layout) })
            .setPositiveButton("保存") { _,_->finish(false) }
            .setNegativeButton("取消",null)
        if(existing!=null) d.setNeutralButton(if(wrong) "移出错题本" else "移除卡片") { _,_->
            save(update(meta,kind,null),false)
        } else d.setNeutralButton(if(wrong) "保存并练习" else "保存并遮挡") { _,_->finish(true) }
        d.show()
    }

    internal fun scan(kind: Kind, pickingAnswer:Boolean=false): Shelf {
        val result = Shelf()
        val clips=mutableMapOf<String,MutableMap<String,File>>()
        val solutions=hashSetOf<Pair<String,String>>()
        for (e in Repo.all().filter { it.type==EntryType.NOTEBOOK }.sortedByDescending { it.modified }) {
            val book = Repo.loadIndex(e.id) ?: continue
            val source = WrongBooks.source(book.id,book.pages)
            if (source != null) {
                result.workbooks.putIfAbsent(source,book.id)
                result.pageCounts[book.id]=book.pages.count { p ->
                    val key=WrongBooks.key(p,book.id)
                    if(key!=null && p.layerState.contains(SolutionSheet.LAYER)) solutions.add(book.id to key)
                    key!=null
                }
            }
            else result.documents.add(e)
            for ((i,p) in book.pages.withIndex()) for (item in p.items) {
                if (item.meta.isEmpty()) continue
                val meta = Knowledge.meta(item.meta)
                val data = record(meta,kind)
                val ref = meta.optJSONObject("source")
                val excerpt = item is ImageItem && ref != null && !meta.optBoolean("summary")
                if (data==null && !excerpt) continue
                val origin = ref?.optString("doc")?.takeIf { it.isNotBlank() }
                    ?: data?.optString("origin")?.takeIf { it.isNotBlank() } ?: e.id
                val title = e.name+" · 第 "+(i+1)+" 页"
                val image = if (excerpt && item.fileName==File(item.fileName).name)
                    File(Repo.notebookDir(e.id),item.fileName) else null
                if(kind==Kind.REVIEW && image!=null) clips.getOrPut(item.uid) { mutableMapOf() }[e.id]=image
                val card = Card(e.id,p.id,item.uid,title,data ?: JSONObject().put("question",title),origin,image)
                if (data!=null) result.cards.add(card)
                if (excerpt && (pickingAnswer || (data==null && p.canEdit(item)))) result.excerpts.add(card)
            }
        }
        for (card in result.cards) {
            card.workbook=result.workbooks[card.origin]?.takeIf { (it to card.key) in solutions }
            if(kind==Kind.REVIEW) card.clipFiles=clips
        }
        return result
    }

    // The saved source is a fast path. A move across panes preserves the item
    // identifier, so the library index can still resolve older or moved questions.
    fun questionRecord(state:JSONObject,origin:String,key:String):JSONObject? {
        val source=state.optString("questionBook")
        if (source.isNotEmpty() && Repo.getActive(source)!=null) {
            val page=Repo.loadIndex(source)?.pages?.find { it.id==state.optString("questionPage") }
            val item=page?.items?.find { it.uid==state.optString("questionItem") }
            if(item!=null) return record(Knowledge.meta(item.meta),Kind.WRONG)
        }
        return scan(Kind.WRONG).cards.firstOrNull { it.origin==origin && it.key==key }?.data
    }

    fun practice(a: Activity, kind: Kind, book: String, page: String, item: String, focus: Boolean=true) {
        a.prepare("正在准备练习…",{ scan(kind) }) { shelf ->
            val card = shelf.cards.find { it.book==book && it.page==page && it.item==item }
            if (card==null) a.notice("未找到这条记录，请重新选择")
            else if (kind==Kind.WRONG) WrongBooks.open(a,shelf,card.origin,card.key,focus)
            else practiceDeck(a,listOf(card)) {}
        }
    }

    fun show(a:Activity,kind:Kind) = StudyHome(a,kind).show()

    fun pickExcerpt(a:Activity,title:String,candidates:List<Card>,picked:(Card)->Unit) {
        if (candidates.isEmpty()) {
            a.notice("还没有可选的摘录，请用顶栏剪刀框选内容")
            return
        }
        val labels=candidates.mapIndexed { i,card ->
            val origin=Repo.getActive(card.origin)?.name?.takeIf { card.origin!=card.book }
            "摘录 ${i+1}    "+(origin ?: card.title)+"\n"+(if(origin==null) "第 ${i+1} 份摘录" else "收录于 "+card.title)
        }
        AlertDialog.Builder(a).setTitle(title)
            .setAdapter(StudyRows(a,labels,candidates.map { it.preview })) { _,i -> picked(candidates[i]) }
            .setNegativeButton("取消",null).show()
    }

    fun addFromShelf(a:Activity,kind:Kind,shelf:Shelf,origin:String?=null,added:()->Unit={}) {
        val wrong=kind==Kind.WRONG
        val choices=shelf.excerpts.filter { origin==null || it.origin==origin }
        val title=if(wrong) "选择题目摘录" else "选择卡片正面"
        pickExcerpt(a,title,choices) { card ->
            save(a,card,kind,create=true,change={ data ->
                data.put("question",card.title).put("origin",card.origin)
                if(!wrong) data.put("due",0L)
            }) {
                added()
                practice(a,kind,card.book,card.page,card.item)
            }
        }
    }

    fun practiceDeck(a:Activity,cards:List<Card>,onGraded:()->Unit) {
        fun turn(index:Int) {
            val card=cards.getOrNull(index) ?: return a.notice("本轮已完成")
            ReviewSheet.open(a,card,index,cards.size) {
                onGraded()
                turn(index+1)
            }
        }
        turn(0)
    }
    fun actions(a:Activity,shelf:Shelf) {
        val cards=shelf.cards
        a.chooseItem("错题整理",listOf("逐题查看与解析","随机重做","导出错题 PDF（无答案）","导出错题 PDF（含解析）")) {
            when(it) {
                0 -> reviewWrong(a,cards,0)
                1 -> reviewWrong(a,cards.shuffled(),0)
                else -> export(a,shelf,it==3)
            }
        }
    }

    /** Merge with the current metadata so a review never replaces the other study record. */
    internal fun save(a:Activity, card:Card, kind:Kind, create:Boolean=false, change:(JSONObject)->Unit, done:()->Unit) {
        val live=(a as? EditorActivity)?.openStudyBook(card.book)
        var saved: JSONObject? = null
        fun apply(nb:Notebook):Boolean {
            val page=checkNotNull(nb.pages.find { it.id==card.page })
            val item=checkNotNull(page.items.find { it.uid==card.item })
            if (create) check(page.canEdit(item))
            val m=Knowledge.meta(item.meta)
            val existing=record(m,kind)
            val data=if(create) { check(existing==null); JSONObject() } else checkNotNull(existing)
            change(data)
            val old=item.meta
            item.meta=update(m,kind,data)
            if(live!=null && !(a as EditorActivity).saveStudyBook(nb)) {
                item.meta=old
                error("保存失败")
            }
            saved=data
            return true
        }
        fun complete(success:Boolean) {
            if (!success) { a.notice("未能保存，请检查摘录是否已移动或删除"); return }
            saved?.let { data -> data.keys().forEach { card.data.put(it,data.get(it)) } }
            done()
        }
        if (live!=null) complete(runCatching { apply(live) }.isSuccess)
        else a.prepare("正在保存…",{
            runCatching { Repo.updateStoredBook(card.book,::apply) }.isSuccess
        },::complete)
    }

    internal fun picture(card:Card,reveal:Boolean,questionOnly:Boolean=false, book:Notebook?=null):Bitmap? {
        val nb=book ?: Repo.loadNotebook(card.book) ?:return null
        val source=nb.pages.find { it.id==card.page } ?:return null
        val idx=source.items.indexOfFirst { it.uid==card.item }
        val t=source.items.getOrNull(idx) ?: return null
        val members = card.data.optJSONArray("members")
        // Render a standalone excerpt from the stored PNG. Including its destination
        // page would bake in annotations or an unrelated PDF behind its margins.
        if (members==null && t is ImageItem && Knowledge.meta(t.meta).has("source")) {
            val file = File(Repo.notebookDir(card.book),t.fileName)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeFile(file.path,options)
            options.inJustDecodeBounds=false
            while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize.coerceAtLeast(1)>2500)
                options.inSampleSize=options.inSampleSize.coerceAtLeast(1)*2
            return BitmapFactory.decodeFile(file.path,options)
        }
        val page = if (members != null) {
            val ids = (0 until members.length()).mapTo(hashSetOf(card.item)) { members.optString(it) }
            source.snapshotCopy(content = source.items.filter { it.uid in ids })
        } else if (questionOnly && (t is ImageItem || t is TextItem)) source.snapshotCopy(content=listOf(t))
        else source.snapshotCopy()
        val rect = RectF()
        for (item in if (members == null) listOf(t) else page.items) {
            if (item is TextItem) com.inknote.app.ink.PageRenderer.layoutText(item)
            rect.union(item.bounds)
        }
        if (members == null && t is TapeItem) {
            page.items[idx] = t.withRevealed(reveal)
            rect.inset(-64f,-65f)
        } else {
            if (members != null) page.items = ArrayList(page.items.map {
                if (it is TapeItem) it.withRevealed(reveal) else it
            })
            rect.inset(-8f,-8f)
        }
        val dir=Repo.notebookDir(card.book)
        val pdf=nb.pdfFile?.takeIf { page.pdfIndex >= 0 }?.let { PdfPages(File(dir,it)) }
        return try {
            Exporter.renderCroppedRegion(page,rect,dir,pdf)
        } finally { pdf?.close() }
    }
    internal fun solution(card:Card,book:Notebook?=null):Bitmap? {
        val id=card.workbook ?: return null
        val nb=book?.takeIf { it.id==id } ?: Repo.loadNotebook(id) ?: return null
        val sheet=nb.pages.firstOrNull { WrongBooks.key(it,id)==card.key } ?: return null
        return SolutionSheet.preview(sheet,Repo.notebookDir(id))
    }

    private fun reviewWrong(a:Activity,cards:List<Card>,index:Int) {
        val card=cards.getOrNull(index) ?: return
        lateinit var dlg:AlertDialog
        val box=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL;setPadding(32,0,32,0) }
        val d=card.data
        box.addView(TextView(a).apply { text=d.optString("question");textSize=18f })
        val image=ImageView(a).apply { adjustViewBounds=true;maxHeight=a.resources.displayMetrics.heightPixels/3 }
        box.addView(image)
        box.addView(a.pill("打开错题本练习") { dlg.dismiss();practice(a,Kind.WRONG,card.book,card.page,card.item) })
        box.addView(a.pill("另存一次作答") {
            Practice.wrong(a, card.book, card.item, d.optString("question"),
                listOf(d.optString("answer"), d.optString("reason")).filter { it.isNotBlank() }.joinToString("\n"),
                { picture(card, true) }) {
                picture(card, false, questionOnly = true)
            }
        })
        val answer=TextView(a).apply { textSize=16f }
        box.addView(answer)
        val written=ImageView(a).apply { adjustViewBounds=true }
        box.addView(written)
        dlg=AlertDialog.Builder(a).setTitle("错题 "+(index+1)+" / "+cards.size)
            .setView(ScrollView(a).apply { addView(box) }).setNegativeButton("退出",null)
            .setNeutralButton("回到笔记") { _,_->Knowledge.open(a,Knowledge.ref(card.book,card.page)) }
            .setPositiveButton("查看答案",null).show()
        var shown=false
        fun render(reveal:Boolean) {
            App.bg {
                val bmp=runCatching { picture(card,reveal) }.getOrNull()
                val explanation=if(reveal) runCatching { solution(card) }.getOrNull() else null
                App.ui {
                    if(shown==reveal && dlg.isShowing) {
                        image.setImageBitmap(bmp)
                        written.setImageBitmap(explanation)
                    }
                }
            }
        }
        render(false)
        val next=dlg.getButton(AlertDialog.BUTTON_POSITIVE)
        next.setOnClickListener {
            if(!shown) {
                shown=true;render(true)
                next.text=if (index+1<cards.size) "下一题" else "完成"
                answer.text=listOf(d.optString("answer"),d.optString("reason"),card.title).filter { it.isNotBlank() }.joinToString("\n")
            } else {
                dlg.dismiss()
                if (index+1<cards.size) reviewWrong(a,cards,index+1)
            }
        }
    }
    private fun export(a:Activity,shelf:Shelf,answers:Boolean) {
        val cards=shelf.cards
        App.bg {
            val result=runCatching {
                val out=File.createTempFile("review_",".pdf",Exporter.exportDir(a))
                val pdf=PdfDocument()
                try {
                    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=16f }
                    var count=0
                    var source: Notebook? = null
                    var workbook: Notebook? = null
                    for((idx,card) in cards.withIndex()) {
                        var pg=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++count).create())
                        var top=50f
                        fun lines(s:String) {
                            for(line in s.lineSequence()) {
                                var start=0
                                while(start<line.length) {
                                    if(top>805f) {
                                        pdf.finishPage(pg); pg=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++count).create());top=50f
                                    }
                                    val n=paint.breakText(line,start,line.length,true,515f,null).coerceAtLeast(1)
                                    pg.canvas.drawText(line,start,start+n,40f,top,paint)
                                    start+=n;top+=24
                                }
                            }
                        }
                        lines((idx+1).toString()+". "+card.data.optString("question"))
                        if (source?.id != card.book) source = Repo.loadNotebook(card.book)
                        fun draw(b:Bitmap) {
                            val scale=minOf(510f/b.width,350f/b.height)
                            if(top+b.height*scale>795) {
                                pdf.finishPage(pg);pg=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++count).create());top=50f
                            }
                            pg.canvas.drawBitmap(b,null,RectF(40f,top,40+b.width*scale,top+b.height*scale),paint)
                            top+=b.height*scale+35f;b.recycle()
                        }
                        picture(card,answers,book=source)?.let(::draw)
                        if(answers) {
                            lines(card.data.optString("answer")+"\n"+card.data.optString("reason"))
                            if(workbook?.id!=card.workbook) workbook=card.workbook?.let(Repo::loadNotebook)
                            solution(card,workbook)?.let(::draw)
                        }
                        pdf.finishPage(pg)
                    }
                    out.outputStream().use { pdf.writeTo(it) }
                } finally { pdf.close() }
                out
            }
            App.ui {
                if(!a.isDestroyed) result.fold({ Exporter.shareFile(a,it,"application/pdf") },
                    { Toast.makeText(a,"导出失败",Toast.LENGTH_SHORT).show() })
            }
        }
    }
}
