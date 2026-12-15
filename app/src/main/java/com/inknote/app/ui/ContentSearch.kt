package com.inknote.app.ui

import android.app.*
import android.graphics.RectF
import android.view.*
import android.widget.*
import com.inknote.app.App
import com.inknote.app.data.*
import com.inknote.app.model.*
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import org.json.*
import java.io.File

internal object PdfReader {
    private fun <T> load(a:Activity,book:Notebook,get:(PDDocument)->T,show:(T)->Unit) {
        App.bg {
            val result=runCatching {
                PDDocument.load(File(Repo.notebookDir(book.id),book.pdfFile!!)).use { get(it) }
            }
            App.ui {
                if(a.isFinishing || a.isDestroyed) return@ui
                result.fold(show) { Toast.makeText(a,"无法读取 PDF 文字或目录",Toast.LENGTH_SHORT).show() }
            }
        }
    }
    fun outline(a:Activity,book:Notebook,go:(Int)->Unit) {
        load(a,book,{ doc->
            val rows=mutableListOf<Pair<String,Int>>()
            fun collect(parent:com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode,depth:Int) {
                if(depth>24) return
                for(n in parent.children()) {
                    if(rows.size>=3000) return
                    val dest=runCatching { n.findDestinationPage(doc) }.getOrNull()
                    val i=if(dest==null) -1 else doc.pages.indexOf(dest)
                    val p=if(i<0) -1 else book.pages.indexOfFirst { it.pdfIndex==i }
                    if(p>=0) rows.add(("  ".repeat(depth)+n.title+"   ·   "+(p+1)) to p)
                    collect(n,depth+1)
                }
            }
            doc.documentCatalog.documentOutline?.let { collect(it,0) }
            rows
        }) { rows->
            if(rows.isEmpty()) Toast.makeText(a,"此 PDF 没有可跳转的内置目录",Toast.LENGTH_SHORT).show()
            else AlertDialog.Builder(a).setTitle("PDF 目录").setItems(rows.map { it.first }.toTypedArray()) { _,i->go(rows[i].second) }.show()
        }
    }
    private class Glyphs(val p:Page):PDFTextStripper() {
        val text=StringBuilder()
        val boxes=mutableListOf<RectF?>()
        override fun writeString(value:String,positions:MutableList<TextPosition>) {
            for(pos in positions) {
                val w=p.contentWidth/pos.pageWidth
                val h=p.contentHeight/pos.pageHeight
                val x=p.marginLeft+pos.x*w
                val y=p.marginTop+pos.y*h
                val b=RectF(x,y-pos.height*h*1.24f,x+pos.width*w,y+pos.height*h*.18f)
                text.append(pos.unicode)
                repeat(pos.unicode.length) { boxes.add(b) }
            }
        }
        override fun writeWordSeparator() { text.append(' ');boxes.add(null) }
        override fun writeLineSeparator() { text.append('\n');boxes.add(null) }
        fun lines(s:Int,e:Int):List<RectF> {
            val rows=mutableListOf<RectF>()
            for(b in boxes.subList(s,e).filterNotNull()) {
                val last=rows.lastOrNull()
                if(last!=null && kotlin.math.abs(last.centerY()-b.centerY())<b.height()*.55f && b.left-last.right<b.height()*2) last.union(b)
                else rows.add(RectF(b))
            }
            return rows
        }
    }
    fun choose(a:Activity,book:Notebook,pi:Int,mark:(List<RectF>)->Unit) {
        val p=book.pages[pi]
        if(p.pdfIndex<0) { Toast.makeText(a,"本页没有 PDF 背景",Toast.LENGTH_SHORT).show();return }
        load(a,book,{ doc-> Glyphs(p).apply {
            startPage=p.pdfIndex+1;endPage=startPage;sortByPosition=true;getText(doc)
        } }) { glyphs->
            if(glyphs.text.isBlank()) { Toast.makeText(a,"本页没有可选取的文字层",Toast.LENGTH_SHORT).show();return@load }
            val v=TextView(a).apply {
                setPadding(36,16,36,16);text=glyphs.text.toString();textSize=17f;setTextIsSelectable(true)
            }
            val d=AlertDialog.Builder(a).setTitle("长按选择文字 · 第 "+(pi+1)+" 页")
                .setView(ScrollView(a).apply { addView(v) }).setNegativeButton("关闭",null)
                .setPositiveButton("高亮选区",null).show()
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val s=minOf(v.selectionStart,v.selectionEnd)
                val end=maxOf(v.selectionStart,v.selectionEnd)
                if(s<0 || s==end) Toast.makeText(a,"请长按文字选择范围",Toast.LENGTH_SHORT).show()
                else { mark(glyphs.lines(s,end));d.dismiss() }
            }
        }
    }
}

internal object ContentSearch {
    private val cache get()=File(App.instance.cacheDir,"content-index").apply { mkdirs() }
    private fun textIndex(f:File,name:String,build:()->JSONArray):JSONArray {
        val index=File(cache,name+".json")
        val key=f.lastModified().toString()+"-"+f.length()
        runCatching {
            if(index.exists()) {
                val data=JSONObject(index.readText())
                if(data.getString("key")==key) return data.getJSONArray("rows")
            }
        }
        val rows=build()
        Repo.atomicWrite(index,JSONObject().put("key",key).put("rows",rows).toString().toByteArray())
        return rows
    }
    private fun indexed(e:LibEntry):JSONArray {
        val id=e.id
        val f=when(e.type) {
            EntryType.MARKDOWN -> Repo.mdFile(id)
            EntryType.XMIND -> Repo.xmindFile(id)
            EntryType.NOTEBOOK -> File(Repo.notebookDir(id),"notebook.bin")
            else -> return JSONArray()
        }
        return textIndex(f,id) {
            val rows=JSONArray()
            fun add(text:String,title:String,ref:JSONObject) {
                if(text.isNotBlank()) rows.put(JSONArray().put(text).put(title).put(ref))
            }
            when(e.type) {
                EntryType.MARKDOWN -> add(f.readText(),"Markdown",Knowledge.ref(id))
                EntryType.XMIND -> {
                    fun visit(n:XMindNode) {
                        add(n.title+" "+n.note+" "+n.labels.joinToString(" "),"思维导图",Knowledge.ref(id,node=n.id))
                        n.children.forEach(::visit)
                    }
                    XMindParser.parse(f).forEach { visit(it.root) }
                }
                EntryType.NOTEBOOK -> {
                    val nb=Repo.loadNotebook(id) ?: error("无法打开")
                    val pdf=nb.pdfFile?.let { file->
                        runCatching {
                            textIndex(File(f.parentFile,file),id+"_pdf") {
                                PDDocument.load(File(f.parentFile,file)).use { doc->
                                    val arr=JSONArray()
                                    val strip=PDFTextStripper().apply { sortByPosition=true }
                                    for(i in 1..doc.numberOfPages) {
                                        strip.startPage=i;strip.endPage=i
                                        arr.put(strip.getText(doc))
                                    }
                                    arr
                                }
                            }
                        }.getOrNull()
                    }
                    nb.pages.forEachIndexed { i,p->
                        val label="第 "+(i+1)+" 页"
                        add(p.bookmarkLabel+" "+p.notes,label,Knowledge.ref(id,p.id))
                        if(p.pdfIndex>=0) add(pdf?.optString(p.pdfIndex).orEmpty(),"PDF · "+label,Knowledge.ref(id,p.id))
                        for(item in p.items) {
                            if(item is TextItem) add(item.text,label,Knowledge.ref(id,p.id,item.bounds))
                            if(item.meta.isNotBlank()) {
                                val m=Knowledge.meta(item.meta)
                                add(m.optString("question")+" "+m.optString("answer")+" "+m.optString("reason"),label,Knowledge.ref(id,p.id,item.bounds))
                            }
                        }
                    }
                }
                else->Unit
            }
            rows
        }
    }
    fun dialog(a:Activity,initial:String,only:String?=null,go:((JSONObject)->Unit)?=null) {
        val query=EditText(a).apply { hint="输入关键词";setText(initial);isSingleLine=true }
        val info=TextView(a).apply { text="搜索已有文字、书签、标签和节点，不识别手写与图片。" }
        val results=ListView(a)
        val box=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL;setPadding(32,0,32,0)
            addView(query);addView(info);addView(results,-1,(a.resources.displayMetrics.heightPixels*.48f).toInt()) }
        val dlg=AlertDialog.Builder(a).setTitle(if(only==null) "书架全文搜索" else "文档内搜索")
            .setView(box).setPositiveButton("搜索",null).setNegativeButton("关闭",null).show()
        var generation=0
        fun search() {
            val term=query.text.toString().trim()
            if(term.isEmpty())return
            val g=++generation
            info.text="正在更新本地文字索引…";results.adapter=null
            App.bg {
                val hits=mutableListOf<Pair<String,JSONObject>>()
                var errors=0
                for(e in Repo.all().filter { it.type!=EntryType.FOLDER && (only==null || it.id==only) }) {
                    try {
                        if(only==null && e.name.contains(term,true)) hits.add(e.name to Knowledge.ref(e.id))
                        val rows=indexed(e)
                        for(i in 0 until rows.length()) {
                            val item=rows.getJSONArray(i);val text=item.getString(0)
                            val at=text.indexOf(term,ignoreCase=true)
                            if(at<0) continue
                            val snippet=text.substring(maxOf(0,at-14),minOf(text.length,at+term.length+36)).replace('\n',' ')
                            hits.add((e.name+" · "+item.getString(1)+"\n"+snippet) to item.getJSONObject(2))
                        }
                    } catch(_:Exception) { errors++ }
                }
                App.ui {
                    if(!dlg.isShowing || g!=generation) return@ui
                    info.text="匹配 "+hits.size+" 项"+if(errors>0) " · $errors 份未索引" else ""
                    results.adapter=ArrayAdapter(a,android.R.layout.simple_list_item_1,hits.map { it.first })
                    results.setOnItemClickListener { _,_,i,_->
                        dlg.dismiss()
                        val ref=hits[i].second
                        if(go!=null) go(ref) else Knowledge.open(a,ref,term)
                    }
                }
            }
        }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { search() }
        query.setOnEditorActionListener { _,_,_->search();true }
        if(initial.isNotBlank()) search()
    }
}
