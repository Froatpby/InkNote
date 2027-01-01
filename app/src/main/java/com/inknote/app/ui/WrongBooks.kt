package com.inknote.app.ui

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.RectF
import com.inknote.app.App
import com.inknote.app.data.Exporter
import com.inknote.app.data.Repo
import com.inknote.app.data.Versions
import com.inknote.app.model.*
import org.json.JSONObject
import java.io.File

internal object WrongBooks {
    private const val SOURCE = "wrongSource"
    private const val OWNER = "wrongOwner"
    private const val ITEM = "wrongItem"

    fun source(book: Notebook) = source(book.id, book.pages)
    fun source(id: String, pages: List<Page>) = wrongBookSource(id, pages)
    fun key(page: Page, owner: String): String? {
        if (!page.layerState.contains(ITEM)) return null
        return key(Knowledge.meta(page.layerState),owner)
    }
    fun key(state:JSONObject,owner:String):String? = state.takeIf { it.optString(OWNER)==owner }
        ?.optString(ITEM)?.takeIf { it.isNotBlank() }

    internal data class Workbook(val book:Notebook,val page:Int,val changed:Boolean,val missing:List<String>)
    internal data class Capture(val card:Study.Card,val source:JSONObject,val image:Bitmap)

    fun open(a:Activity,shelf:Study.Shelf,origin:String,target:String?=null,focus:Boolean=true,capture:Capture?=null) {
        a.prepare(if (focus) "正在打开错题本…" else "正在整理错题页…",{ prepare(shelf,origin,target,capture) }) { (book,at,changed,missing) ->
            if(focus && target!=null && key(book.pages[at],book.id)!=target) {
                if(a is EditorActivity && changed) a.showWorkbook(book,at,true,false)
                a.notice("未找到这道题的题面，请检查原摘录")
                return@prepare
            }
            val fromHome=(a as? AppearanceActivity)?.studyHome?.isShowing==true
            if (a is EditorActivity && (!focus || !fromHome || a.openStudyBook(book.id)!=null))
                a.showWorkbook(book,at,changed,focus)
            else if (focus) Knowledge.open(a,Knowledge.ref(book.id,book.pages[at].id))
            if (missing.isNotEmpty()) a.notice("有 ${missing.size} 道题的原图缺失，已保留其余练习页")
            else if (!focus) a.notice("已保存到「${book.title}」")
            if (!focus) {
                if (a is LibraryActivity) {
                    a.refreshStudyShelf()
                    Study.show(a,Study.Kind.WRONG)
                }
            }
        }
    }

    internal class Clip private constructor(val file:File,val width:Int,val height:Int) {
        companion object {
            fun stage(a:Activity,image:Bitmap):Clip {
                try {
                    val file=File.createTempFile("pending_solution_",".png",a.cacheDir)
                    return try {
                        file.outputStream().use { Exporter.writePng(image,it) }
                        Clip(file,image.width,image.height)
                    } catch(e:Exception) {
                        file.delete()
                        throw e
                    }
                } finally { image.recycle() }
            }
        }
    }

    fun saveExplanation(a:Activity,q:Study.Question,answer:String,reason:String,clips:List<Clip> = emptyList(),
                        failed:()->Unit={},done:()->Unit) {
        val face=q.face ?: return failed()
        val live=(a as? EditorActivity)?.openStudyBook(face.book)
        val files=clips.map { File(Repo.notebookDir(face.book),"solution_"+newId()+".png") }
        val created=mutableListOf<File>()
        val changedText=answer!=q.card.data.optString("answer") || reason!=q.card.data.optString("reason")
        fun apply(book:Notebook):Boolean {
            val page=checkNotNull(book.pages.find { it.id==face.page && key(it,book.id)==q.key }) { "错题已移动，请重新打开" }
            val item=checkNotNull(page.items.find { it is ImageItem && it.uid==face.item && it.layer=="base" })
            val oldState=page.layerState
            val oldMeta=item.meta
            val state=JSONObject(oldState)
            if(changedText) state.put("editedAnswer",true).put("answerText",answer).put("answerReason",reason)
            if(clips.isNotEmpty()) {
                state.getJSONObject("layers").put(SolutionSheet.LAYER,JSONObject()
                    .put("name","题目解析").put("locked",true).put("hidden",true))
            }
            var top=(page.items.asSequence().filter { it.layer==SolutionSheet.LAYER }
                .maxOfOrNull { it.bounds.bottom } ?: 0f)+24f
            val appended=clips.mapIndexed { index,clip ->
                val scale=minOf(540f/clip.width,630f/clip.height)
                val bounds=RectF(26f,top,26f+clip.width*scale,top+clip.height*scale)
                top=bounds.bottom+24f
                ImageItem(files[index].name,bounds).apply { layer=SolutionSheet.LAYER }
            }
            val meta=Knowledge.meta(oldMeta)
            val linked=meta.optJSONObject(Study.Kind.REVIEW.key)
            if(changedText && linked?.optString("exerciseKey")==q.key && linked.optBoolean("followAnswer")) {
                linked.put("answer",answer)
                item.meta=meta.toString()
            }
            val before=if(live!=null && appended.isNotEmpty()) ArrayList(page.items) else null
            page.layerState=state.toString()
            if(appended.isNotEmpty()) { page.items.addAll(appended);page.touch() }
            if(live!=null) {
                try {
                    val editor=a as EditorActivity
                    val saved=if(before==null) editor.saveStudyBook(book) else editor.saveExplanationImages(book,page,before)
                    check(saved) { "保存失败，请重试" }
                } catch(e:Exception) {
                    if(before!=null) { page.items=before;page.touch() }
                    page.layerState=oldState
                    item.meta=oldMeta
                    throw e
                }
            }
            return true
        }
        fun complete() {
            if(clips.isNotEmpty()) q.card.workbook=face.book
            q.card.data.put("answer",answer).put("reason",reason)
            if(face.data.optBoolean("followAnswer")) face.data.put("answer",answer)
            done()
            (a as? AppearanceActivity)?.studyHome?.reload()
        }
        a.prepare("正在保存解析…",{
            runCatching {
                for((index,file) in files.withIndex()) {
                    check(file.parentFile?.isDirectory==true) { "错题本已移除" }
                    Versions.linkOrCopy(clips[index].file,file)
                    created.add(file)
                }
                if(live==null) Repo.updateStoredBook(face.book,::apply)
                Unit
            }.onFailure { created.forEach { file -> file.delete() } }
        }) { stored ->
            val result=if(live!=null && stored.isSuccess) runCatching { apply(live) } else stored
            result.fold({ complete() },{
                failed()
                if(stored.isSuccess) created.forEach { file -> file.delete() }
                a.notice(it.message ?: "保存失败")
            })
        }
    }

    private fun page(owner:String,card:Study.Card,file:String,w:Int,h:Int,capture:Capture?): Page {
        val state = JSONObject().put(OWNER,owner).put(SOURCE,card.origin).put(ITEM,card.key)
            .put("current","answer").put("layers",JSONObject()
                .put("base",JSONObject().put("name","题面").put("locked",true))
                .put("answer",JSONObject().put("name","练习")))
        state.put("questionBook",card.book).put("questionPage",card.page).put("questionItem",card.item)
        state.put("answerText",card.data.optString("answer")).put("answerReason",card.data.optString("reason"))
        val scale = minOf(539f/w,480f/h)
        val width = w*scale
        val height = h*scale
        val top = 53f
        val left = (Page.A4_W-width)/2f
        val label = card.data.optString("question").ifBlank { card.title }.lineSequence().first().take(36)
        return Page(template=Template.BLANK,height=maxOf(Page.A4_H,top+height+545f),
            bookmarkLabel=label,layerState=state.toString()).apply {
            items.add(TextItem(label,28f,18f,539f,13f,0xff12685f.toInt()))
            val image=ImageItem(file,RectF(left,top,left+width,top+height))
            if(capture!=null) {
                image.uid=card.item
                image.meta=JSONObject().put("source",capture.source).put("captureOwner",owner)
                    .put(Study.Kind.WRONG.key,card.data).toString()
                state.put("questionBook",owner).put("questionPage",id)
                layerState=state.toString()
            }
            items.add(image)
            items.add(TextItem("练习",28f,top+height+23f,539f,12f,0xff65857c.toInt()))
        }
    }

    @Synchronized
    fun prepare(shelf:Study.Shelf,origin:String,target:String?=null,capture:Capture?=null): Workbook {
        val restored=target?.let { k -> shelf.removedSources.find { it.origin==origin && it.key==k } }
        val cards = (shelf.cards.filter { it.origin==origin } + listOfNotNull(capture?.card,restored)).distinctBy { it.key }
        if(capture!=null) check(capture.card.origin==origin && Repo.getActive(origin)!=null) { "原书已移除，请重新选择" }
        val id = shelf.workbooks[origin] ?: if (shelf.generation==Repo.libraryGeneration.get()) null
        else Repo.all().firstOrNull { entry ->
            entry.type==EntryType.NOTEBOOK && Repo.loadIndex(entry.id)?.let { source(it.id,it.pages) }==origin
        }?.id
        val book = if (id!=null) checkNotNull(Repo.loadNotebook(id)?.takeIf { source(it)==origin }) { "错题本已移动，请重新打开" }
            else Notebook(newId(),(Repo.getActive(origin)?.name ?: cards.firstOrNull()?.title ?: "摘录")+" · 错题本")
        val existing = book.pages.mapNotNullTo(hashSetOf()) { key(it,book.id) }
        WorkbookDeletion.removed(book.id,book.pages).filterTo(existing) { it!=restored?.key }
        val missing = cards.filter { it.key !in existing }
        val unreadable = mutableListOf<String>()
        val staging = File(App.instance.cacheDir,"questions_"+newId())
        val pages = mutableListOf<Page>()
        val files = linkedMapOf<String,File>()
        val complete = try {
            if(missing.isNotEmpty()) {
                check(staging.mkdir()) { "无法准备题面，请检查可用空间" }
                var source:Notebook?=null
                for(card in missing) {
                    val direct=capture?.takeIf { it.card===card }
                    if(direct==null && source?.id!=card.book) source=Repo.loadNotebook(card.book)
                    val bmp = direct?.image ?: try { Study.picture(card,false,true,source) } catch (_: java.io.IOException) { null }
                    if (bmp==null) {
                        unreadable.add(card.key)
                        continue
                    }
                    val file=File(staging,"question_"+newId()+".png")
                    try {
                        val sheet=page(book.id,card,file.name,bmp.width,bmp.height,direct)
                        pages.add(sheet)
                        file.outputStream().use { Exporter.writePng(bmp,it) }
                        files[file.name]=file
                        val original=if(direct!=null) null else source?.pages?.firstOrNull { it.id==card.page }
                        val members=card.data.optJSONArray("members")
                        val taped=original?.items?.any { item ->
                            item is TapeItem && (item.uid==card.item || (members!=null &&
                                (0 until members.length()).any { members.optString(it)==item.uid }))
                        }==true
                        if(taped) {
                            val revealed=Study.picture(card,true,true,source)
                            if(revealed!=null) try {
                                val answer=File(staging,"solution_"+newId()+".png")
                                answer.outputStream().use { Exporter.writePng(revealed,it) }
                                files[answer.name]=answer
                                val state=Knowledge.meta(sheet.layerState)
                                state.getJSONObject("layers").put(SolutionSheet.LAYER,JSONObject()
                                    .put("name","题目解析").put("locked",true).put("hidden",true))
                                sheet.layerState=state.toString()
                                sheet.items.add(ImageItem(answer.name,RectF((sheet.items[1] as ImageItem).rect))
                                    .apply { layer=SolutionSheet.LAYER })
                            } finally { revealed.recycle() }
                        }
                    } finally { if(direct==null) bmp.recycle() }
                }
            }
            when {
                id==null -> {
                    check(pages.isNotEmpty()) { "没有可用的题面，请检查原摘录图片" }
                    book.pages.addAll(pages)
                    Repo.publishBook(book,origin,files)
                    shelf.workbooks[origin]=book.id
                    runCatching { Exporter.saveCover(book.id,book.pages.first(),Repo.notebookDir(book.id)) }
                    book
                }
                pages.isEmpty() -> book
                else -> Repo.updateStoredBook(id) { current ->
                    check(source(current)==origin) { "错题本已改变，请重新打开" }
                    val keys=current.pages.mapNotNullTo(hashSetOf()) { key(it,id) }
                    if(restored!=null) WorkbookDeletion.restore(id,current.pages,restored.key)
                    keys.addAll(WorkbookDeletion.removed(id,current.pages))
                    val append=pages.filter { key(it,id) !in keys }
                    for (p in append) for (image in p.items.filterIsInstance<ImageItem>()) {
                        val name=image.fileName
                        Versions.linkOrCopy(files.getValue(name),File(Repo.notebookDir(id),name))
                    }
                    current.pages.addAll(append)
                }
            }
        } finally { staging.deleteRecursively() }
        val index = target?.let { k -> complete.pages.indexOfFirst { key(it,complete.id)==k }.takeIf { it>=0 } }
            ?: if(id!=null && pages.isNotEmpty()) complete.pages.indexOfFirst { it.id==pages.first().id }.coerceAtLeast(0)
            else complete.lastPage.coerceIn(complete.pages.indices)
        val question = complete.pages[index].items.firstOrNull { it.layer=="base" && it is ImageItem } as? ImageItem
        if (question!=null) com.inknote.app.ink.ImageCache.get(File(Repo.notebookDir(complete.id),question.fileName))
        return Workbook(complete,index,pages.isNotEmpty(),unreadable)
    }
}
