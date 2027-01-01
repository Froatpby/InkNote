package com.inknote.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.RectF
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.core.view.doOnLayout
import com.inknote.app.App
import com.inknote.app.data.Repo
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.OverlayView
import com.inknote.app.ink.PdfPages
import com.inknote.app.model.EntryType
import com.inknote.app.model.ImageItem
import com.inknote.app.model.Page
import org.json.JSONObject
import java.io.File

internal object ReviewSource {
    fun question(a:Activity, sheet:Page) {
        val face=sheet.items.firstOrNull { it is ImageItem && it.layer=="base" }
        Knowledge.meta(face?.meta).optJSONObject("source")?.let {
            show(a,it,"返回错题")
            return
        }
        val state=Knowledge.meta(sheet.layerState)
        val book=state.optString("questionBook")
        val page=state.optString("questionPage")
        val item=state.optString("questionItem")
        if(book.isBlank() || page.isBlank()) return a.notice("这道题没有原文记录")
        a.prepare("正在定位原文…",{
            val mark=Repo.loadIndex(book)?.pages?.find { it.id==page }?.items?.find { it.uid==item }
            Knowledge.meta(mark?.meta).optJSONObject("source") ?: Knowledge.ref(book,page,mark?.bounds)
        }) { show(a,it,"返回错题") }
    }

    fun show(a:Activity,ref:JSONObject,label:String="返回复习") {
        Knowledge.chooseSource(a,ref) { part ->
            val doc=Repo.getActive(part.optString("doc"))
            if(doc==null) return@chooseSource a.notice("来源已移除，仍可继续练习")
            if(doc.type!=EntryType.NOTEBOOK) return@chooseSource Knowledge.open(a,part)
            val page=part.optString("page")
            val dir=Repo.notebookDir(doc.id)
            val live=(a as? EditorActivity)?.openStudyBook(doc.id)
            val wait=AlertDialog.Builder(a).setMessage("正在打开原文…").show()
            App.bg {
                val result=runCatching {
                    val book=checkNotNull(live ?: Repo.loadNotebook(doc.id))
                    book to book.pdfFile?.let { PdfPages(File(dir,it)) }
                }
                App.ui {
                    if(a.isDestroyed || a.isFinishing || !wait.isShowing) {
                        result.getOrNull()?.second?.close()
                        return@ui
                    }
                    wait.dismiss()
                    val (book,pdf)=result.getOrElse { return@ui a.notice("原文暂时无法打开") }
                    val index=book.pages.indexOfFirst { it.id==page }
                    if(index<0) {
                        pdf?.close()
                        return@ui a.notice("原文所在页已移除")
                    }
                    val bounds=part.optString("region").split(",").mapNotNull { it.toFloatOrNull() }
                    val rect=if(bounds.size==4 && bounds.all { it.isFinite() })
                        RectF(bounds[0],bounds[1],bounds[2],bounds[3]) else null
                    val frame=OverlayView(a)
                    val cv=InkCanvasView(a).apply {
                        readOnly=true
                        displayWhite=Palette.current.paper
                        overlay=frame
                        setDocument(book,dir,pdf,index)
                        doOnLayout { focusPage(page,rect) }
                    }
                    val content=a.column().apply {
                        addView(FrameLayout(a).apply {
                            addView(cv,-1,-1)
                            addView(frame,-1,-1)
                        },LinearLayout.LayoutParams(-1,0,1f))
                    }
                    val dialog=AlertDialog.Builder(a).setTitle(doc.name+" · 只读")
                        .setView(content).setPositiveButton(label,null).create()
                    dialog.setOnDismissListener { pdf?.close() }
                    dialog.show()
                    dialog.window?.setLayout(-1,-1)
                }
            }
        }
    }
}
