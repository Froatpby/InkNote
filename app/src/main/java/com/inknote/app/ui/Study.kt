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
    private data class Card(val book:String,val page:String,val item:String,val title:String,val data:JSONObject)
    fun edit(a:Activity,data:JSONObject,initial:String,save:(String)->Unit) {
        val layout=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL;setPadding(34,0,34,0) }
        fun field(h:String,value:String)=EditText(a).apply { hint=h;setText(value);layout.addView(this) }
        val q=field("题目或复习提示",data.optString("question",initial))
        val answer=field("答案与解析，可留空",data.optString("answer"))
        val reason=field("错因与 #知识点",data.optString("reason"))
        val error=CheckBox(a).apply { text="加入错题本";isChecked=data.optBoolean("mistake") }
        layout.addView(error)
        val d=AlertDialog.Builder(a).setTitle("复习卡片").setView(ScrollView(a).apply { addView(layout) })
            .setPositiveButton("保存"){_,_->
                data.put("question",q.text.toString().ifBlank {initial}).put("answer",answer.text.toString())
                    .put("reason",reason.text.toString()).put("mistake",error.isChecked).put("due",0L)
                save(data.toString())
            }.setNegativeButton("取消",null)
        if(data.has("question")) d.setNeutralButton("移除卡片") { _,_->
            for(k in listOf("question","answer","reason","mistake","due","interval")) data.remove(k)
            save(data.toString())
        }
        d.show()
    }

    fun show(a:Activity) {
        App.bg {
            val cards=mutableListOf<Card>()
            for(e in Repo.all().filter { it.type==EntryType.NOTEBOOK }) {
                val b=Repo.loadNotebook(e.id) ?: continue
                for((i,p) in b.pages.withIndex()) for(t in p.items) if(t.meta.isNotEmpty()) {
                    val d=Knowledge.meta(t.meta)
                    if(d.has("question")) cards.add(Card(e.id,p.id,t.uid,e.name+" · 第 "+(i+1)+" 页",d))
                }
            }
            val due=cards.filter { it.data.optLong("due")<=System.currentTimeMillis() }
            val wrong=cards.filter { it.data.optBoolean("mistake") }
            App.ui {
                if(a.isDestroyed) return@ui
                if(cards.isEmpty()) {
                    AlertDialog.Builder(a).setTitle("学习中心").setMessage("套索选中摘录、文字或胶带，打开「资料 → 加入复习卡或错题本」创建复习卡片。勾选「加入错题本」可集中练习。").setPositiveButton("知道了",null).show()
                    return@ui
                }
                val menu=listOf("今日复习 · "+due.size,"错题重做 · "+wrong.size,"随机练习 · "+cards.size,
                    "导出错题 PDF（无答案）","导出错题 PDF（含解析）")
                AlertDialog.Builder(a).setTitle("学习中心").setItems(menu.toTypedArray()) { _,i->
                    val list=when(i){0->due;2->cards;else->wrong}
                    if(list.isEmpty()) Toast.makeText(a,"暂无内容",Toast.LENGTH_SHORT).show()
                    else if(i>=3) export(a,list,i==4) else review(a,list.shuffled(),0)
                }.show()
            }
        }
    }

    private fun picture(card:Card,reveal:Boolean,questionOnly:Boolean=false):Bitmap? {
        val nb=Repo.loadNotebook(card.book) ?:return null
        val page=nb.pages.find { it.id==card.page } ?:return null
        val idx=page.items.indexOfFirst { it.uid==card.item }
        val t=page.items.getOrNull(idx) ?: return null
        if(t is TextItem) com.inknote.app.ink.PageRenderer.layoutText(t)
        if(questionOnly && (t is ImageItem || t is TextItem)) page.items = arrayListOf(t)
        val rect=RectF(t.bounds)
        if(t is TapeItem) {
            page.items[idx]=t.withRevealed(reveal)
            rect.inset(-64f,-65f)
        } else rect.inset(-8f,-8f)
        val dir=Repo.notebookDir(card.book)
        val pdf=nb.pdfFile?.let { PdfPages(File(dir,it)) }
        val tmp=File.createTempFile("card_",".png",App.instance.cacheDir)
        return try {
            Exporter.renderCroppedRegionToFile(page,rect,dir,pdf,tmp)
            BitmapFactory.decodeFile(tmp.path)
        } finally { tmp.delete();pdf?.close() }
    }
    private fun review(a:Activity,cards:List<Card>,index:Int) {
        val card=cards.getOrNull(index) ?: run { Toast.makeText(a,"本轮已完成",Toast.LENGTH_SHORT).show();return }
        val box=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL;setPadding(32,0,32,0) }
        val d=card.data
        box.addView(TextView(a).apply { text=d.optString("question");textSize=18f })
        val image=ImageView(a).apply { adjustViewBounds=true;maxHeight=a.resources.displayMetrics.heightPixels/3 }
        box.addView(image)
        box.addView(a.pill("手写重做") {
            Practice.wrong(a, card.book, card.item, d.optString("question"),
                listOf(d.optString("answer"), d.optString("reason")).filter { it.isNotBlank() }.joinToString("\n"),
                { picture(card, true) }) {
                picture(card, false, questionOnly = true)
            }
        })
        val answer=TextView(a).apply { textSize=16f }
        box.addView(answer)
        val dlg=AlertDialog.Builder(a).setTitle("复习 "+(index+1)+" / "+cards.size)
            .setView(ScrollView(a).apply { addView(box) }).setNegativeButton("退出",null)
            .setNeutralButton("回到笔记") { _,_->Knowledge.open(a,Knowledge.ref(card.book,card.page)) }
            .setPositiveButton("查看答案",null).show()
        var shown=false
        fun render(reveal:Boolean) {
            App.bg {
                val bmp=runCatching { picture(card,reveal) }.getOrNull()
                App.ui { if(shown==reveal && dlg.isShowing) image.setImageBitmap(bmp) }
            }
        }
        render(false)
        val next=dlg.getButton(AlertDialog.BUTTON_POSITIVE)
        next.setOnClickListener {
            if(!shown) {
                shown=true;render(true);next.text="掌握程度"
                answer.text=listOf(d.optString("answer"),d.optString("reason"),card.title).filter { it.isNotBlank() }.joinToString("\n")
            } else {
                AlertDialog.Builder(a).setItems(arrayOf("忘记了","困难","一般","简单")) { _,ix->
                    val days=d.optInt("interval",1).coerceAtLeast(1)
                    val newDays=listOf(0,1,days*2,days*4)[ix].coerceAtMost(365)
                    val nb=Repo.loadNotebook(card.book)
                    val t=nb?.pages?.find { it.id==card.page }?.items?.find { it.uid==card.item }
                    if(t!=null) {
                        val m=Knowledge.meta(t.meta)
                        m.put("interval",newDays).put("due",System.currentTimeMillis()+if(newDays==0) 600000L else 86400000L*newDays)
                        t.meta=m.toString()
                        runCatching { Repo.saveNotebook(nb);Repo.touch(nb.id) }.onFailure { Toast.makeText(a,"进度保存失败",Toast.LENGTH_SHORT).show() }
                    }
                    dlg.dismiss();review(a,cards,index+1)
                }.show()
            }
        }
    }
    private fun export(a:Activity,cards:List<Card>,answers:Boolean) {
        App.bg {
            val result=runCatching {
                val out=File.createTempFile("review_",".pdf",Exporter.exportDir(a))
                val pdf=PdfDocument()
                try {
                    val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize=16f }
                    var count=0
                    for((idx,card) in cards.withIndex()) {
                        var pg=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++count).create())
                        var top=50f
                        fun lines(s:String) {
                            for(line in s.lines()) {
                                var rest=line
                                while(rest.isNotEmpty()) {
                                    if(top>805f) {
                                        pdf.finishPage(pg); pg=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++count).create());top=50f
                                    }
                                    val n=paint.breakText(rest,true,515f,null).coerceAtLeast(1)
                                    pg.canvas.drawText(rest.take(n),40f,top,paint)
                                    rest=rest.drop(n);top+=24
                                }
                            }
                        }
                        lines((idx+1).toString()+". "+card.data.optString("question"))
                        picture(card,answers)?.let { b->
                            val scale=minOf(510f/b.width,350f/b.height)
                            if(top+b.height*scale>795) {
                                pdf.finishPage(pg);pg=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++count).create());top=50f
                            }
                            pg.canvas.drawBitmap(b,null,RectF(40f,top,40+b.width*scale,top+b.height*scale),paint)
                            top+=b.height*scale+35f;b.recycle()
                        }
                        if(answers) lines(card.data.optString("answer")+"\n"+card.data.optString("reason"))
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
