package com.inknote.app

import android.content.Intent
import android.graphics.*
import android.view.MotionEvent
import com.inknote.app.data.*
import com.inknote.app.ink.*
import com.inknote.app.model.*
import com.inknote.app.ui.*
import java.io.File
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=App::class, qualifiers="mdpi")
class BookToolsTest {
    private fun create() = Repo.createNotebook("课堂",null,0,Template.GRID,-1,600f,840f).id
    private fun ink(y:Float=70f) = Stroke(StrokeKind.PEN,Color.BLUE,2f,floatArrayOf(10f,y,1f,40f,y+3,1f))
    @Test fun historySurvivesSaveAndRestoresDeletedPageById() {
        val id=create()
        val nb=Repo.loadNotebook(id)!!
        nb.pages[0].items.add(ink()); nb.pages.add(Page())
        Repo.saveNotebook(nb); Versions.capture(id,"删页前")
        val saved=Versions.list(id).first()
        val first=nb.pages.removeAt(0)
        nb.pages[0].notes="之后的笔记"
        Repo.saveNotebook(nb)
        val past=Versions.read(id,saved)
        assertEquals(2,past.pages.size); assertEquals("删页前",saved.reason)
        val recovered=Versions.restored(nb,past,0)
        assertEquals(first.id,recovered.pages[0].id)
        assertEquals("之后的笔记",recovered.pages[1].notes)
        val again=Versions.restored(recovered,past,0)
        assertEquals(2,again.pages.size)
        assertEquals("",Versions.restored(nb,past,null).pages[1].notes)
        assertEquals(1,Repo.loadNotebook(id)!!.pages.size)
        val copy=Repo.publishBook(Notebook(newId(),"副本",past.pages),id)
        assertEquals(2,Repo.loadNotebook(copy.id)!!.pages.size)
        assertNotEquals(id,copy.id)
    }
    @Test fun versionsRespectRetentionAndKeepLatest() {
        val id=create(); Versions.capture(id,"a"); Versions.capture(id,"b")
        val old=Versions.list(id).last().file
        assertTrue(old.renameTo(File(old.parentFile,"1_old.bin")))
        Versions.prune(id)
        assertEquals("b",Versions.list(id).single().reason)
        Versions.capture(id,"auto",true)
        assertEquals(1,Versions.list(id).size)
    }
    @Test fun gapPreviewUndoAndCancel() {
        val p=Page(width=600f,height=840f,items=arrayListOf(ink(),ink(800f)))
        val view=InkCanvasView(App.instance)
        view.layout(0,0,600,900);view.setDocument(Notebook("g","g",arrayListOf(p)),App.instance.cacheDir,null)
        fun drag(apply:Boolean) {
            view.beginGap()
            for ((action,y) in listOf(0 to 300f,2 to 430f,1 to 430f)) {
                val e=MotionEvent.obtain(0,10,action,240f,y,0);view.onTouchEvent(e);e.recycle()
            }
            assertEquals(840f,p.height,0f);view.endGap(apply)
        }
        drag(false); assertEquals(840f,p.height,0f)
        drag(true); assertTrue(p.height>900f)
        assertEquals(70f,(p.items.first() as Stroke).points[1],0f)
        assertTrue((p.items.last() as Stroke).points[1]>910f)
        view.undoAction();assertEquals(840f,p.height,0f)
        view.redoAction();assertTrue(p.height>900f)
    }
    @Test fun gapClampsAndProtectsPdfAndLockedObjects() {
        val p=Page(items=arrayListOf(ink(),ink(130f)))
        val move=PageGap(p,60f,100f)
        val shifted=move.preview(-500f)
        assertEquals(-25f,move.shift,0.001f)
        assertEquals(p.items.last().uid,shifted.items.last().uid)
        assertTrue(runCatching { PageGap(p,60f,71f) }.isFailure)
        p.layerState="""{"layers":{"base":{"locked":true}}}"""
        assertTrue(runCatching { PageGap(p,60f,100f) }.isFailure)
        p.layerState="";p.pdfIndex=0;p.marginLeft=120f
        assertTrue(runCatching { PageGap(p,200f,100f) }.isFailure)
        val margin=PageGap(p,50f,100f).preview(2000f)
        assertEquals(p.height,margin.height,0f)
        assertEquals(p.height,margin.items.last().bounds.bottom,0.01f)
    }
    @Test fun practiceKeepsScanAndAnswersSeparate() {
        val id=create(); val nb=Repo.loadNotebook(id)!!
        val file=File(Repo.notebookDir(id),"img_a.png");file.writeText("scan contents")
        val image=ImageItem(file.name,RectF(0f,0f,100f,100f))
        nb.pages.first().items.addAll(listOf(image,ink()))
        Repo.saveNotebook(nb)
        val round=Practice.clean(nb);Repo.publishBook(round,id)
        val copy=Repo.loadNotebook(round.id)!!
        val page=copy.pages.single(); assertFalse(page.canEdit(page.items.single()))
        assertEquals("scan contents",File(Repo.notebookDir(copy.id),file.name).readText())
        val view=InkCanvasView(App.instance);view.setDocument(copy,Repo.notebookDir(copy.id),null)
        view.putText(0,null,TextItem("答案",5f,160f,160f,16f,-1))
        assertEquals("answer",page.items.last().layer)
        val next=Practice.clean(copy)
        assertEquals(id,Practice.root(next));assertEquals(1,next.pages.single().items.size)
        view.clearPage(0);assertEquals(1,page.items.size)
        assertEquals(2,Repo.loadNotebook(id)!!.pages.single().items.size)
        nb.pages.first().pdfIndex=0
        assertTrue(Practice.clean(nb).pages.first().items.isEmpty())
        assertEquals(2,Practice.clean(nb,true).pages.first().items.size)
    }
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun annotationsGroupVisibleStrokesAndBacklinksAndExport() {
        val id=create();val nb=Repo.loadNotebook(id)!!
        val page=nb.pages.first();page.items.addAll(listOf(ink(),ink(77f),ink(160f)))
        page.layerState="""{"layers":{"hidden":{"hidden":true}}}"""
        page.items.add(ink(500f).apply { layer="hidden" })
        val linked=ImageItem("img.png",RectF(2f,2f,3f,3f)).apply {
            meta=org.json.JSONObject().put("source",Knowledge.ref(id,page.id,RectF(2f,3f,20f,40f))).toString()
        }
        val other=Notebook("other","test", arrayListOf(Page(items=arrayListOf(linked))))
        val result=AnnotationSummary.collect(nb,sequenceOf(other))
        assertEquals(listOf("摘录","手写","手写"),result.map { it.type })
        assertEquals(Color.BLUE,result[1].color);assertEquals(0f,result.first().rect.left,0f)
        val controller=Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,id)).setup()
        val book=AnnotationSummary.output(controller.get(),nb,result,false).second!!
        val summary=Repo.loadNotebook(book)!!
        assertEquals(3,summary.pages.sumOf { it.items.size })
        assertTrue(Versions.resources(summary).all { File(Repo.notebookDir(book),it).length()>0 })
        assertEquals(id,Knowledge.meta(summary.pages[0].items[0].meta).getJSONObject("source").getString("doc"))
        assertEquals(2,AnnotationSummary.collect(nb,sequenceOf(summary)).size)
        val pdf=AnnotationSummary.output(controller.get(),nb,result,true).first!!
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(pdf).use { doc ->
            assertTrue(doc.numberOfPages > 0)
            assertTrue(doc.getPage(0).resources.xObjectNames.iterator().hasNext())
        }
        controller.pause().stop().destroy()
    }
    private fun views(v: android.view.View): List<android.view.View> = listOf(v) + if (v is android.view.ViewGroup)
        (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    @Test fun toolbarEraserReturnsOnLiftOnlyWhenEnabledEvenOnBlankPaper() {
        val id = create()
        val c = Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,id)).setup()
        val all = views(c.get().window.decorView)
        val cv = all.filterIsInstance<InkCanvasView>().first()
        cv.layout(0,0,600,840)
        Prefs.stylusOnly = false
        val eraser = all.filterIsInstance<ToolButtonView>().first { it.glyph == ToolGlyph.ERASER }
        eraser.performClick()
        for (mode in listOf(0, 1)) {
            assertEquals(mode,Prefs.getInt("autoPen",0))
            for (action in listOf(0,2,1)) {
                val e = MotionEvent.obtain(1000,1000L+action,action,200f,350f,0)
                cv.onTouchEvent(e); e.recycle()
                assertEquals(if (mode == 1 && action == 1) Tool.PEN else Tool.ERASER,cv.tool)
            }
            Prefs.putInt("autoPen",1-mode)
        }
        assertTrue(cv.notebook!!.pages[0].items.isEmpty()); c.pause().stop().destroy()
    }
    @Test fun previewAndRestoreOnePageLeavesOtherPageIntact() {
        val id = create()
        val nb = Repo.loadNotebook(id)!!
        nb.pages[0].items.add(ink()); nb.pages.add(Page())
        Repo.saveNotebook(nb); Versions.capture(id,"手动保存")
        nb.pages[0].items.clear(); nb.pages[1].notes="保留最新内容"; Repo.saveNotebook(nb)
        val c = Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,id)).setup()
        val loop=org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun dialog()=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        fun choose(i:Int) {
            val list=dialog().listView
            assertTrue(list.performItemClick(list.adapter.getView(i,null,list),i,list.adapter.getItemId(i)))
            loop.idle()
        }
        fun waitFor(condition:()->Boolean) {
            repeat(180) { loop.idle(); if(condition()) return; Thread.sleep(10) }; fail("history timeout")
        }
        var restored: Notebook?=null
        HistoryDialog.show(c.get(),nb,0,{ restored=it },{ fail("unexpected copy") })
        choose(2)
        waitFor { dialog()?.getButton(-1)?.text == "恢复选项" }
        dialog().getButton(-1).performClick(); loop.idle(); choose(0)
        assertEquals("恢复",dialog().getButton(-1).text)
        dialog().getButton(-1).performClick(); waitFor { restored!=null }
        assertEquals(1,restored!!.pages[0].items.size)
        val saved = Repo.loadNotebook(id)!!
        assertEquals(1,saved.pages[0].items.size);assertEquals("保留最新内容",saved.pages[1].notes)
        assertTrue(Versions.read(id,Versions.list(id).first { it.reason=="恢复前" }).pages[0].items.isEmpty())
        c.pause().stop().destroy()
    }
    @Test fun insertPanelStartsGapAndCancelReturnsToWriting() {
        val id = create()
        val c = Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,id)).setup()
        val root = c.get().window.decorView
        fun click(text:String) = views(root).first {
            it.isShown && (it.contentDescription==text || it is android.widget.TextView && it.text==text)
        }.performClick()
        val canvas = views(root).filterIsInstance<InkCanvasView>().first()
        assertTrue(click("插入"))
        val popup = EditorActivity::class.java.getDeclaredField("activePopup").run {
            isAccessible = true
            get(c.get()) as android.widget.PopupWindow
        }
        val insert = views(popup.contentView).filterIsInstance<android.widget.TextView>().first { it.text == "插入空白" }
        assertTrue((insert.parent.parent as android.view.View).performClick())
        assertFalse(popup.isShowing)
        assertTrue(canvas.spacing)
        assertTrue(click("取消")); assertFalse(canvas.spacing)
        assertFalse(canvas.busyForRefresh)
        c.pause().stop().destroy()
    }
    @Test fun wrongAnswerIsIndependentAndKeepsItsQuestion() {
        val id=create()
        val c = Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,id)).setup()
        val a=c.get()
        val loop=org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun picture()=Bitmap.createBitmap(400,120,Bitmap.Config.ARGB_8888)
        Practice.wrong(a,id,"question_id","求解","1",::picture,::picture)
        fun dialog()=org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        fun waitFor(condition:()->Boolean) {
            repeat(120) { loop.idle(); if(condition()) return; Thread.sleep(10) }; fail("dialog timeout")
        }
        waitFor { dialog()?.getButton(-1)?.text == "保存作答" }
        fun find(v: android.view.View): InkCanvasView? {
            if (v is InkCanvasView) return v
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        val dlg=dialog()
        val cv=requireNotNull(find(dlg.window!!.decorView))
        cv.layout(0,0,600,840)
        Prefs.stylusOnly=false
        for ((action,x) in listOf(0 to 20f,2 to 130f,1 to 220f)) {
            val event=MotionEvent.obtain(2000,2000+x.toLong(),action,x,400f,0)
            cv.onTouchEvent(event); event.recycle()
        }
        assertEquals(3,cv.notebook!!.pages.first().items.size)
        dlg.getButton(-1).performClick()
        waitFor { !dlg.isShowing }
        val done=Repo.loadNotebook(Repo.all().single { it.id!=id }.id)!!
        assertEquals("card_"+id+"_question_id",Practice.root(done))
        assertEquals("answer",done.pages.first().items.last().layer)
        assertTrue(Versions.resources(done).all { File(Repo.notebookDir(done.id),it).length()>0 })
        assertTrue(Repo.loadNotebook(id)!!.pages.first().items.isEmpty())
        c.pause().stop().destroy()
    }
    @Test fun staleSyncCannotReplaceNewerDiskContent() {
        val id=create();val x=Exchange();x.read()
        x.changed.add(id);x.records.getValue("$id/e").put("name","from pc")
        val out=File(App.instance.cacheDir,"stage/incoming")
        x.stage(out);x.prepare(out)
        val nb=Repo.loadNotebook(id)!!;nb.pages.first().items.add(ink());Repo.saveNotebook(nb)
        assertTrue(runCatching { x.applyStage(out) }.isFailure)
        assertEquals(1,Repo.loadNotebook(id)!!.pages.first().items.size)
    }
}
