package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.*
import android.widget.*
import androidx.core.widget.doAfterTextChanged
import com.inknote.app.App
import com.inknote.app.data.*
import com.inknote.app.ink.PdfPages
import com.inknote.app.model.*
import org.json.JSONObject
import java.io.File

internal object Study {
    internal data class Card(val book:String, val page:String, val item:String, val title:String,
                             val data:JSONObject, val origin:String, val preview:File?) {
        var workbook:String?=null
        var snapshot:File?=null
        var captureSource:JSONObject?=null
        var sourceLabel:String?=null
        var clipFiles:Map<String,Map<String,File>> = emptyMap()
        val key get() = data.optString("exerciseKey").ifBlank {
            if (item.startsWith("legacy_")) "$page/$item" else item
        }
    }
    internal data class Question(val key:String,val title:String,val image:File?,val card:Card,
                                 val current:Boolean=false,val bookmarked:Boolean=false,val face:Card?=null,
                                 val editedAnswer:Boolean=false) {
        val hasSolution get() = card.workbook!=null || card.data.optString("answer").isNotBlank()
    }
    internal class Shelf {
        val generation = Repo.libraryGeneration.get()
        val documents = mutableListOf<LibEntry>()
        val cards = mutableListOf<Card>()
        val removedSources = mutableListOf<Card>()
        val excerpts = mutableListOf<Card>()
        val workbooks = linkedMapOf<String,String>()
        val questions = linkedMapOf<String,MutableList<Question>>()
        fun wrongDeck() = questions.values.flatMap { group -> group.map { it.card } }
    }
    enum class Kind(val key:String,val label:String) {
        REVIEW("reviewCard","复习卡片"), WRONG("wrongQuestion","错题本")
    }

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

    fun edit(a:Activity,meta:JSONObject,kind:Kind,initial:String,canCrop:Boolean,
             preview:()->Bitmap?,save:(String,Boolean)->Unit) {
        val existing=record(meta,kind)
        val data=existing ?: JSONObject()
        val wrong=kind == Kind.WRONG
        val pad=UiKit.dp(a,20f)
        val layout=LinearLayout(a).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(pad,0,pad,0)
            isFocusableInTouchMode=true
        }
        val picture=ImageView(a).apply { contentDescription="选区预览" }
        val status=TextView(a).apply { text="正在生成预览…";gravity=android.view.Gravity.CENTER }
        if(existing==null) layout.addView(FrameLayout(a).apply {
            addView(picture,-1,-1)
            addView(status,-1,-1)
        },-1,minOf(UiKit.dp(a,248f),a.resources.displayMetrics.heightPixels/3))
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
            .setPositiveButton(if(existing==null) "确认添加" else "保存") { _,_->finish(false) }
            .setNegativeButton("取消",null)
        if(existing!=null) d.setNeutralButton(if(wrong) "解除错题标记" else "移除卡片") { _,_->
            AlertDialog.Builder(a).setTitle(if(wrong) "解除错题标记？" else "移除这张卡片？")
                .setMessage(if(wrong) "原笔记上的错题标记和记录将移除。已经生成的错题页和练习笔迹仍会保留。"
                    else "卡片的背面、遮挡和复习进度会一同移除。原笔记和错题仍会保留。")
                .setNegativeButton("取消",null).setPositiveButton(if(wrong) "解除" else "移除") { _,_ ->
                    save(update(meta,kind,null),false)
                }.show()
        } else d.setNeutralButton(if(wrong) "保存并练习" else "保存并遮挡") { _,_->finish(true) }
        val dialog=d.show()
        dialog.window?.setLayout(minOf(UiKit.dp(a,740f),(a.resources.displayMetrics.widthPixels*.95f).toInt()),-2)
        if(existing!=null) return
        val buttons=listOf(dialog.getButton(AlertDialog.BUTTON_POSITIVE),dialog.getButton(AlertDialog.BUTTON_NEUTRAL))
        buttons.forEach { it.isEnabled=false }
        App.bg {
            val bmp=runCatching(preview).getOrNull()
            App.ui {
                if(!dialog.isShowing || a.isFinishing || a.isDestroyed) bmp?.recycle()
                else if(bmp==null) status.text="选区预览失败，请重新选择"
                else {
                    picture.setImageBitmap(bmp)
                    if(wrong && canCrop) {
                        val trim=a.command("裁剪题目",com.inknote.app.R.drawable.ic_crop) {
                            ScanSheet(a,bmp,false).preview(PhotoCrop.read(data)) { crop,result ->
                                data.put("questionCrop",crop.json())
                                picture.setImageBitmap(result)
                            }
                        }
                        layout.addView(trim,1,LinearLayout.LayoutParams(-2,-2).apply { gravity=android.view.Gravity.END })
                    }
                    status.visibility=android.view.View.GONE
                    buttons.forEach { it.isEnabled=true }
                }
            }
        }
    }

    internal fun scan(kind: Kind, pickingAnswer:Boolean=false): Shelf {
        val result = Shelf()
        val clips=mutableMapOf<String,MutableMap<String,File>>()
        val solutions=hashSetOf<Pair<String,String>>()
        val removed=mutableMapOf<String,Set<String>>()
        val locations=ExcerptLocations()
        val originals=mutableMapOf<Pair<String,String>,JSONObject>()
        val linked=mutableListOf<Pair<Card,JSONObject>>()
        for (e in Repo.all().filter { it.type==EntryType.NOTEBOOK }.sortedByDescending { it.modified }) {
            val book = Repo.loadIndex(e.id) ?: continue
            locations.add(e.id,e.name,book.pages)
            val source = WrongBooks.source(book.id,book.pages)
            if (source != null) {
                result.workbooks.putIfAbsent(source,book.id)
                if(kind==Kind.WRONG && result.workbooks[source]==book.id)
                    removed[source]=WorkbookDeletion.removed(book.id,book.pages)
                for((i,p) in book.pages.withIndex()) {
                    val state=Knowledge.meta(p.layerState)
                    val key=WrongBooks.key(state,book.id) ?: continue
                    if(book.hasItems(p,SolutionSheet.LAYER)) solutions.add(book.id to key)
                    if(kind!=Kind.WRONG || result.workbooks[source]!=book.id) continue
                    val photo=p.items.firstOrNull { it is ImageItem && it.layer=="base" } as? ImageItem
                    val file=photo?.fileName?.takeIf { File(it).name==it }?.let { File(Repo.notebookDir(book.id),it) }
                    val label=p.bookmarkLabel.ifBlank { "第 ${i+1} 题" }
                    val stored=JSONObject().put("question",label).put("answer",state.optString("answerText"))
                        .put("reason",state.optString("answerReason"))
                    val fallback=Card(book.id,p.id,key,label,stored,source,file)
                    val face=if(photo!=null && file!=null) {
                        val review=Knowledge.meta(photo.meta).optJSONObject(Kind.REVIEW.key)
                        Card(book.id,p.id,photo.uid,label,review ?: JSONObject(),source,file)
                    } else null
                    result.questions.getOrPut(source) { mutableListOf() }
                        .add(Question(key,label,file,fallback,i==book.lastPage,p.bookmarked,face,state.optBoolean("editedAnswer")))
                }
            }
            else result.documents.add(e)
            for ((i,p) in book.pages.withIndex()) for (item in p.items) {
                if (item.meta.isEmpty()) continue
                val meta = Knowledge.meta(item.meta)
                val captured=meta.has("captureOwner")
                val data = meta.optJSONObject(kind.key) ?: record(meta,kind)
                if(kind==Kind.REVIEW && data!=null && data.has("exerciseKey")) {
                    if(source!=null && item is ImageItem && item.layer=="base" &&
                        File(item.fileName).name==item.fileName && data.optString("exerciseKey")==WrongBooks.key(p,book.id)) {
                        val card=Card(book.id,p.id,item.uid,e.name+" · 第 "+(i+1)+" 题",data,source,
                            File(Repo.notebookDir(book.id),item.fileName))
                        card.captureSource=meta.optJSONObject("source")
                        if(card.captureSource==null) linked.add(card to Knowledge.meta(p.layerState))
                        result.cards.add(card)
                    }
                    continue
                }
                if(captured && (kind!=Kind.WRONG || meta.optString("captureOwner")!=book.id ||
                        WrongBooks.key(p,book.id)!=item.uid)) continue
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
                card.captureSource=ref
                if(ref!=null && kind==Kind.REVIEW) originals[e.id to item.uid]=ref
                if (data!=null) result.cards.add(card)
                if (excerpt && !captured && (pickingAnswer || (data==null && p.canEdit(item)))) result.excerpts.add(card)
            }
        }
        for((card,state) in linked) {
            val id=state.optString("questionBook")
            val page=state.optString("questionPage")
            if(id.isNotBlank() && page.isNotBlank()) card.captureSource=
                originals[id to state.optString("questionItem")] ?: Knowledge.ref(id,page)
        }
        for(card in result.excerpts.asSequence()+result.cards.asSequence()) {
            if(card.sourceLabel==null) card.sourceLabel=card.captureSource?.let(locations::label)
        }
        if(kind==Kind.WRONG && removed.isNotEmpty()) {
            result.cards.removeAll { card ->
                val deleted=card.key in removed[card.origin].orEmpty()
                if(deleted) result.removedSources.add(card)
                deleted
            }
        }
        for (card in result.cards) {
            card.workbook=result.workbooks[card.origin]?.takeIf { (it to card.key) in solutions }
            if(kind==Kind.REVIEW) card.clipFiles=clips
        }
        if(kind==Kind.WRONG) {
            val byOrigin=result.cards.groupBy { it.origin }
            for(origin in result.questions.keys + byOrigin.keys) {
                val pages=result.questions.getOrPut(origin) { mutableListOf() }
                val remaining=linkedMapOf<String,Card>()
                for(card in byOrigin[origin].orEmpty()) { remaining.putIfAbsent(card.key,card) }
                for((i,q) in pages.withIndex()) {
                    val card=remaining.remove(q.key) ?: q.card
                    if(q.editedAnswer) {
                        card.data.put("answer",q.card.data.optString("answer")).put("reason",q.card.data.optString("reason"))
                    }
                    card.snapshot=q.image
                    card.workbook=result.workbooks[origin]?.takeIf { (it to q.key) in solutions }
                    pages[i]=q.copy(card=card,title=card.data.optString("question").ifBlank { q.title })
                }
                for(card in remaining.values)
                    pages.add(Question(card.key,card.data.optString("question",card.title),card.preview,card))
            }
        }
        return result
    }

    fun questionRecord(state:JSONObject,origin:String,key:String):JSONObject? {
        if(state.optBoolean("editedAnswer")) return JSONObject()
            .put("answer",state.optString("answerText")).put("reason",state.optString("answerReason"))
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
            fun refresh() {
                (a as? AppearanceActivity)?.studyHome?.takeIf { it.isShowing && it.kind==kind }?.render(shelf)
            }
            refresh()
            val card = (shelf.cards.asSequence()+shelf.removedSources.asSequence())
                .find { it.book==book && it.page==page && it.item==item }
            if (card==null) a.notice("未找到这条记录，请重新选择")
            else if (kind==Kind.WRONG) WrongBooks.open(a,shelf,card.origin,card.key,focus)
            else practiceDeck(a,listOf(card),::refresh)
        }
    }

    fun show(a:Activity,kind:Kind) {
        val host=a as? AppearanceActivity
        host?.studyHome?.let {
            if(it.isShowing && it.kind==kind) { it.reload(); return }
            it.dismiss()
        }
        val home=StudyHome(a,kind)
        host?.studyHome=home
        home.show()
    }

    fun pickExcerpt(a:Activity,title:String,candidates:List<Card>,preview:Kind?=null,
                    fromFile:(()->Unit)?=null,picked:(Card)->Unit) {
        if (candidates.isEmpty()) {
            if(fromFile!=null) { fromFile();return }
            a.notice("还没有可选的摘录，请用顶栏剪刀框选内容")
            return
        }
        val labels=candidates.mapIndexed { i,card ->
            val source=card.sourceLabel
            if(source!=null) "摘录 ${i+1}    来源 $source\n收录于 ${card.title}"
            else "摘录 ${i+1}    ${card.title}\n第 ${i+1} 份摘录"
        }
        var indices=candidates.indices.toList()
        fun rows()=StudyRows(a,indices.map { labels[it] },indices.map { candidates[it].preview },preservePageNumbers=true)
        val builder=AlertDialog.Builder(a).setTitle(title)
            .setAdapter(rows(),null)
            .setNegativeButton("取消",null)
        val search=EditText(a).apply {
            hint="搜索书名、来源页或摘录编号"; isSingleLine=true; textSize=15f
        }
        val info=TextView(a).apply { text=title; textSize=18f; paint.isFakeBoldText=true }
        builder.setCustomTitle(a.column().apply {
            isFocusableInTouchMode=true
            addView(info);addView(search)
        })
        if(fromFile!=null) builder.setNeutralButton("从文件摘录") { _,_ -> fromFile() }
        val picker=builder.show()
        picker.window?.setLayout(minOf(UiKit.dp(a,720f),(a.resources.displayMetrics.widthPixels*.95f).toInt()),-2)
        picker.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
        val terms=labels.map(ExcerptLocations::searchable)
        search.doAfterTextChanged {
            val term=ExcerptLocations.searchable(it.toString())
            indices=labels.indices.filter { i -> terms[i].contains(term,true) }
            info.text=if(indices.isEmpty()) "没有匹配的摘录" else a.getString(com.inknote.app.R.string.study_result_count,title,indices.size,labels.size)
            picker.listView.adapter=rows()
        }
        picker.listView.setOnItemClickListener { _,_,i,_ ->
            val card=candidates[indices.getOrNull(i) ?: return@setOnItemClickListener]
            fun accept(selected:Card) {
                if(!picker.isShowing) return
                picker.dismiss()
                picked(selected)
            }
            if(preview==null) accept(card) else ExcerptPreview.show(a,card,preview) { selected,_ -> accept(selected) }
        }
    }

    fun addFromShelf(a:Activity,kind:Kind,shelf:Shelf,origin:String?=null) {
        val wrong=kind==Kind.WRONG
        val choices=shelf.excerpts.filter { origin==null || it.origin==origin }
        val title=if(wrong) "选择题目摘录" else "选择卡片正面"
        val fromFile:(()->Unit)?=if(wrong) ({ StudyCapture.choose(a,shelf,origin) }) else null
        pickExcerpt(a,title,choices,kind,fromFile) { card ->
            save(a,card,kind,create=true,change={ data ->
                data.put("question",card.data.optString("question",card.title)).put("origin",card.origin)
                if(wrong) card.data.optJSONObject("questionCrop")?.let { data.put("questionCrop",it) }
                if(!wrong) data.put("due",0L)
            }) {
                practice(a,kind,card.book,card.page,card.item)
            }
        }
    }

    fun practiceDeck(a:Activity,cards:List<Card>,onFinish:()->Unit) {
        if(cards.isEmpty()) return onFinish()
        ReviewRound(a,cards,onFinish).start()
    }
    fun actions(a:Activity,shelf:Shelf,cards:List<Card> = shelf.wrongDeck()) {
        if (cards.isEmpty()) return a.notice("没有可整理的错题")
        a.chooseItem("错题整理",listOf("逐题查看与解析","随机重做","导出错题 PDF（无答案）","导出错题 PDF（含解析）")) {
            when(it) {
                0 -> reviewWrong(a,shelf,cards,0)
                1 -> reviewWrong(a,shelf,cards.shuffled(),0)
                else -> export(a,cards,it==3)
            }
        }
    }

    fun linkQuestion(a:Activity,q:Question,done:()->Unit) {
        val face=q.face ?: return a.notice("请先打开错题本生成题面")
        if(face.data.has("exerciseKey")) {
            done()
            practice(a,Kind.REVIEW,face.book,face.page,face.item)
            return
        }
        AlertDialog.Builder(a).setTitle("制作复习卡片").setMessage(
            "「${q.title}」将使用错题本里的题面和解析，练习笔迹不会带入。删除这道错题也会删除关联卡片。")
            .setNegativeButton("取消",null)
            .setPositiveButton("确认制卡") { _,_ ->
                save(a,face,Kind.REVIEW,create=true,exerciseKey=q.key,change={ data ->
                    data.put("origin",face.origin).put("question",q.title).put("due",0L)
                        .put("answer",q.card.data.optString("answer")).put("exerciseKey",q.key).put("followAnswer",true)
                }) {
                    done()
                    a.notice("已加入复习卡片")
                    (a as? AppearanceActivity)?.studyHome?.reload()
                }
            }.show()
    }

    fun manageCard(a:Activity,card:Card,done:()->Unit) {
        val meta=JSONObject().put(Kind.REVIEW.key,card.data)
        fun refresh() {
            done()
            (a as? AppearanceActivity)?.studyHome?.reload()
        }
        edit(a,meta,Kind.REVIEW,card.title,false,{ null }) { raw,_ ->
            val changed=Knowledge.meta(raw).optJSONObject(Kind.REVIEW.key)
            if(changed==null) save(a,card,Kind.REVIEW,remove=true,change={},done=::refresh)
            else save(a,card,Kind.REVIEW,change={ data ->
                if(data.optBoolean("followAnswer") && changed.optString("answer")!=card.data.optString("answer"))
                    data.remove("followAnswer")
                data.put("question",changed.optString("question")).put("answer",changed.optString("answer"))
            },done=::refresh)
        }
    }

    internal fun save(a:Activity, card:Card, kind:Kind, create:Boolean=false, exerciseKey:String?=null,
                      remove:Boolean=false,failed:()->Unit={},
                      change:(JSONObject)->Unit, done:()->Unit) {
        val live=(a as? EditorActivity)?.openStudyBook(card.book)
        var saved: JSONObject? = null
        fun apply(nb:Notebook):Boolean {
            val page=checkNotNull(nb.pages.find { it.id==card.page })
            val item=checkNotNull(page.items.find { it.uid==card.item })
            if (create) {
                if(exerciseKey==null) check(page.canEdit(item))
                else check(kind==Kind.REVIEW && item.layer=="base" && WrongBooks.key(page,nb.id)==exerciseKey &&
                    WrongBooks.source(nb)==card.origin)
                check(item is ImageItem && card.preview?.name==item.fileName && card.preview.isFile)
            }
            val m=Knowledge.meta(item.meta)
            val existing=record(m,kind)
            val data=if(create) { check(existing==null); JSONObject() } else checkNotNull(existing)
            change(data)
            val old=item.meta
            item.meta=update(m,kind,if(remove) null else data)
            if(live!=null && !(a as EditorActivity).saveStudyBook(nb)) {
                item.meta=old
                error("保存失败")
            }
            saved=data
            return true
        }
        fun complete(success:Boolean) {
            if (!success) { failed();a.notice("未能保存，请检查摘录是否已移动或删除"); return }
            saved?.let { data -> data.keys().forEach { card.data.put(it,data.get(it)) } }
            done()
        }
        if (live!=null) complete(runCatching { apply(live) }.isSuccess)
        else a.prepare("正在保存…",{
            runCatching { Repo.updateStoredBook(card.book,::apply) }.isSuccess
        },::complete)
    }

    internal fun excerptImage(file:File):Bitmap? {
        if(!file.isFile) return null
        val options=BitmapFactory.Options().apply { inJustDecodeBounds=true; inSampleSize=1 }
        BitmapFactory.decodeFile(file.path,options)
        if(options.outWidth<=0 || options.outHeight<=0) return null
        options.inJustDecodeBounds=false
        while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>2500)
            options.inSampleSize*=2
        return BitmapFactory.decodeFile(file.path,options)
    }

    internal fun picture(card:Card,reveal:Boolean,questionOnly:Boolean=false, book:Notebook?=null):Bitmap? {
        card.snapshot?.let { excerptImage(it) }?.let { return it }
        val nb=book ?: Repo.loadNotebook(card.book) ?:return null
        val source=nb.pages.find { it.id==card.page } ?:return null
        val idx=source.items.indexOfFirst { it.uid==card.item }
        val t=source.items.getOrNull(idx) ?: return null
        val members = card.data.optJSONArray("members")
        if (members==null && t is ImageItem && Knowledge.meta(t.meta).has("source")) {
            val image=excerptImage(File(Repo.notebookDir(card.book),t.fileName)) ?: return null
            val crop=PhotoCrop.read(card.data) ?: return image
            return try { crop.render(image) } finally { image.recycle() }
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
    internal fun solution(card:Card):Bitmap? {
        val id=card.workbook ?: return null
        val nb=Repo.loadNotebook(id) ?: return null
        val sheet=nb.pages.firstOrNull { WrongBooks.key(it,id)==card.key } ?: return null
        return SolutionSheet.preview(sheet,Repo.notebookDir(id))
    }

    private fun reviewWrong(a:Activity,shelf:Shelf,cards:List<Card>,index:Int) {
        val card=cards.getOrNull(index) ?: return
        lateinit var dlg:AlertDialog
        val box=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL;setPadding(32,0,32,0) }
        val d=card.data
        box.addView(TextView(a).apply { text=d.optString("question");textSize=18f })
        val image=ImageView(a).apply { adjustViewBounds=true;maxHeight=a.resources.displayMetrics.heightPixels/3 }
        box.addView(image)
        val status=TextView(a).apply { text="正在载入题面…" }
        box.addView(status)
        box.addView(a.pill("打开错题本练习") { dlg.dismiss();WrongBooks.open(a,shelf,card.origin,card.key) })
        box.addView(a.pill("另存一次作答") {
            Practice.wrong(a, card.book, card.item, d.optString("question"),
                listOf(d.optString("answer"), d.optString("reason")).filter { it.isNotBlank() }.joinToString("\n"),
                { solution(card) ?: picture(card, true, questionOnly=true) }) {
                picture(card, false, questionOnly = true)
            }
        })
        val answer=TextView(a).apply { textSize=16f }
        box.addView(answer)
        val written=ImageView(a).apply { adjustViewBounds=true }
        box.addView(written)
        dlg=AlertDialog.Builder(a).setTitle("错题 "+(index+1)+" / "+cards.size)
            .setView(ScrollView(a).apply { addView(box) }).setNegativeButton("退出",null)
            .setNeutralButton("查看原文",null)
            .setPositiveButton("查看答案",null).show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            ReviewSource.show(a,card.captureSource ?: Knowledge.ref(card.book,card.page),"返回错题")
        }
        var shown=false
        fun render(reveal:Boolean) {
            val keepPrompt=reveal && card.snapshot!=null && image.drawable!=null
            App.bg {
                val bmp=if(keepPrompt) null else runCatching { picture(card,reveal,questionOnly=true) }.getOrNull()
                val explanation=if(reveal) runCatching { solution(card) }.getOrNull() else null
                App.ui {
                    if(shown==reveal && dlg.isShowing) {
                        if(!keepPrompt) image.setImageBitmap(bmp)
                        status.visibility=if(image.drawable==null) android.view.View.VISIBLE else android.view.View.GONE
                        status.text="题面图片缺失，请检查原摘录"
                        written.setImageBitmap(explanation)
                        written.setOnClickListener { if(explanation!=null) ExcerptPreview.zoom(a,explanation) }
                        image.setOnClickListener {
                            (image.drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.let { ExcerptPreview.zoom(a,it) }
                        }
                    } else { bmp?.recycle(); explanation?.recycle() }
                }
            }
        }
        render(false)
        val next=dlg.getButton(AlertDialog.BUTTON_POSITIVE)
        next.setOnClickListener {
            if(!shown) {
                shown=true
                render(true)
                next.text=if (index+1<cards.size) "下一题" else "完成"
                answer.text=listOf(d.optString("answer"),d.optString("reason"),card.title).filter { it.isNotBlank() }.joinToString("\n")
            } else {
                dlg.dismiss()
                if (index+1<cards.size) reviewWrong(a,shelf,cards,index+1)
            }
        }
    }
    private fun export(a:Activity,cards:List<Card>,answers:Boolean) {
        a.notice("正在导出 ${cards.size} 道错题…")
        App.bg {
            val result=runCatching {
                val out=File.createTempFile("review_",".pdf",Exporter.exportDir(a))
                try {
                    WrongPdf.write(cards,answers,out)
                    out
                } catch(e:Throwable) {
                    out.delete()
                    throw e
                }
            }
            App.ui {
                if(!a.isDestroyed && !a.isFinishing) result.fold({ Exporter.shareFile(a,it,"application/pdf") },
                    { a.notice(it.message ?: "导出失败，请重试") })
            }
        }
    }
}
