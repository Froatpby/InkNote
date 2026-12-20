package com.inknote.app.ui

import android.app.Activity
import android.graphics.RectF
import com.inknote.app.App
import com.inknote.app.data.Exporter
import com.inknote.app.data.Repo
import com.inknote.app.data.Versions
import com.inknote.app.model.*
import org.json.JSONObject
import java.io.File

/** A regular notebook with immutable question snapshots and a separate answer layer.
 * The owner id prevents an exported copy or a pasted page becoming a second index. */
internal object WrongBooks {
    private const val SOURCE = "wrongSource"
    private const val OWNER = "wrongOwner"
    private const val ITEM = "wrongItem"

    fun source(book: Notebook) = source(book.id, book.pages)
    fun source(id: String, pages: List<Page>): String? = pages.firstNotNullOfOrNull { page ->
        if (!page.layerState.contains(SOURCE)) null
        else Knowledge.meta(page.layerState).takeIf { it.optString(OWNER)==id }
            ?.optString(SOURCE)?.takeIf { it.isNotBlank() }
    }
    fun key(page: Page, owner: String): String? {
        if (!page.layerState.contains(ITEM)) return null
        return Knowledge.meta(page.layerState).takeIf { it.optString(OWNER)==owner }
            ?.optString(ITEM)?.takeIf { it.isNotBlank() }
    }

    internal data class Workbook(val book:Notebook,val page:Int,val changed:Boolean,val missing:List<String>)

    fun open(a:Activity,shelf:Study.Shelf,origin:String,target:String?=null,focus:Boolean=true) {
        a.prepare(if (focus) "正在打开错题本…" else "正在整理错题页…",{ prepare(shelf,origin,target) }) { (book,at,changed,missing) ->
            if (a is EditorActivity) a.showWorkbook(book,at,changed,focus)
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

    private fun page(owner:String,card:Study.Card,file:String,w:Int,h:Int): Page {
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
            items.add(ImageItem(file,RectF(left,top,left+width,top+height)))
            items.add(TextItem("练习",28f,top+height+23f,539f,12f,0xff65857c.toInt()))
        }
    }

    // Re-read the workbook after rendering. Only append missing keys, never rebuild
    // answer pages from the (possibly older) library listing.
    @Synchronized
    fun prepare(shelf:Study.Shelf,origin:String,target:String?=null): Workbook {
        val cards = shelf.cards.filter { it.origin==origin }.distinctBy { it.key }
        val id = shelf.workbooks[origin] ?: if (shelf.generation==Repo.libraryGeneration.get()) null
        else Repo.all().firstOrNull { entry ->
            entry.type==EntryType.NOTEBOOK && Repo.loadIndex(entry.id)?.let { source(it.id,it.pages) }==origin
        }?.id
        val book = if (id!=null) checkNotNull(Repo.loadNotebook(id)?.takeIf { source(it)==origin }) { "错题本已移动，请重新打开" }
            else Notebook(newId(),(Repo.getActive(origin)?.name ?: cards.firstOrNull()?.title ?: "摘录")+" · 错题本")
        val existing = book.pages.mapNotNullTo(hashSetOf()) { key(it,book.id) }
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
                    if(source?.id!=card.book) source=Repo.loadNotebook(card.book)
                    val bmp = try { Study.picture(card,false,true,source) } catch (_: java.io.IOException) { null }
                    if (bmp==null) {
                        unreadable.add(card.key)
                        continue
                    }
                    val file=File(staging,"question_"+newId()+".png")
                    try {
                        val sheet=page(book.id,card,file.name,bmp.width,bmp.height)
                        pages.add(sheet)
                        file.outputStream().use { Exporter.writePng(bmp,it) }
                        files[file.name]=file
                        val original=source?.pages?.firstOrNull { it.id==card.page }
                        if(original?.items?.any { it is TapeItem && it.uid==card.item }==true) {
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
                    } finally { bmp.recycle() }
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
