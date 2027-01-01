package com.inknote.app.ui

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.inknote.app.data.Repo
import com.inknote.app.model.Notebook
import com.inknote.app.model.Page
import java.io.File

internal object WrongPdf {
    fun write(cards:List<Study.Card>,answers:Boolean,out:File) {
        require(cards.isNotEmpty()) { "请先选择错题" }
        var source:Notebook?=null
        var owner:String?=null
        var solutions:Map<String,Page> = emptyMap()
        fun solution(card:Study.Card):Bitmap? {
            val id=card.workbook ?: return null
            if(owner!=id) {
                val book=checkNotNull(Repo.loadNotebook(id)) { "错题本已移动，请重新选择" }
                solutions=book.pages.mapNotNull { page -> WrongBooks.key(page,id)?.let { it to page } }.toMap()
                owner=id
            }
            val sheet=checkNotNull(solutions[card.key]) { "错题已变化，请重新选择" }
            return SolutionSheet.preview(sheet,Repo.notebookDir(id))
        }

        val pdf=PdfDocument()
        try {
            val ink=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { textSize=15f;color=0xff1e2933.toInt() }
            val accent=Paint(ink).apply { color=0xff12685f.toInt(); isFakeBoldText=true; textSize=16f }
            val small=Paint(ink).apply { color=0xff526570.toInt(); textSize=10f }
            var number=0
            for((idx,card) in cards.withIndex()) {
                fun start():PdfDocument.Page {
                    val page=pdf.startPage(PdfDocument.PageInfo.Builder(595,842,++number).create())
                    page.canvas.drawText(if(answers) "错题本  /  含解析" else "错题本  /  练习",40f,812f,small)
                    page.canvas.drawText(number.toString(),530f,812f,small)
                    return page
                }
                var pg=start()
                var top=52f
                fun space(height:Float) {
                    if(top+height<=780f) return
                    pdf.finishPage(pg)
                    pg=start()
                    top=52f
                }
                fun lines(text:String,paint:Paint=ink) {
                    for(line in text.lineSequence()) {
                        var start=0
                        while(start<line.length) {
                            space(5f)
                            val n=paint.breakText(line,start,line.length,true,515f,null).coerceAtLeast(1)
                            pg.canvas.drawText(line,start,start+n,40f,top,paint)
                            start+=n
                            top+=23f
                        }
                    }
                }
                fun draw(b:Bitmap) {
                    try {
                        val scale=minOf(515f/b.width,if(answers) 340f/b.height else 565f/b.height,1f)
                        space(b.height*scale)
                        pg.canvas.drawBitmap(b,null,RectF(40f,top,40+b.width*scale,top+b.height*scale),ink)
                        top+=b.height*scale+28f
                    } finally { b.recycle() }
                }
                try {
                    lines("${idx+1}. "+card.data.optString("question").ifBlank { card.title },accent)
                    if(card.snapshot==null && source?.id!=card.book) source=Repo.loadNotebook(card.book)
                    val prompt=Study.picture(card,answers && card.snapshot==null,true,source?.takeIf { it.id==card.book })
                    if(prompt!=null) draw(prompt) else lines("题面图片缺失，请检查原摘录")
                    if(answers) {
                        val answer=card.data.optString("answer")
                        val reason=card.data.optString("reason")
                        if(answer.isNotBlank()) lines("解析　$answer")
                        if(reason.isNotBlank()) lines("错因　$reason")
                        solution(card)?.let(::draw)
                    }
                } finally { pdf.finishPage(pg) }
            }
            out.outputStream().use { pdf.writeTo(it) }
        } finally { pdf.close() }
    }
}
