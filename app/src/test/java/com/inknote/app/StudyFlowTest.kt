package com.inknote.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.inknote.app.data.Exporter
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ink.PdfPages
import com.inknote.app.ink.PdfSource
import com.inknote.app.ink.PdfTile
import java.io.File
import com.inknote.app.data.Repo
import com.inknote.app.model.*
import com.inknote.app.ui.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowDialog
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=App::class,qualifiers="w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StudyFlowTest {
    private fun book(name:String="数学")=Repo.loadNotebook(
        Repo.createNotebook(name,null,0,Template.BLANK,-1,600f,840f).id)!!

    @Test fun joinedPdfUsesBothTilesAtOneScaleWithoutLeakingUnselectedContent() {
        val source=object:PdfSource {
            override val pageCount=2
            override fun render(index:Int,widthPx:Int,tile:PdfTile?)=
                Bitmap.createBitmap(widthPx,checkNotNull(tile).heightPx,Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if(index==0) Color.RED else Color.BLUE)
                }
            override fun close() {}
        }
        val pdf=PdfPages(source)
        try {
            val a=Page(pdfIndex=0) to RectF(40f,720f,240f,800f)
            val b=Page(pdfIndex=1,bgColor=Color.WHITE) to RectF(40f,30f,140f,70f)
            val joined=checkNotNull(Exporter.renderCroppedRegions(listOf(a,b),null,pdf))
            assertEquals(600,joined.width)
            assertEquals(360,joined.height)
            assertEquals(Color.RED,joined.getPixel(40,239))
            assertEquals(Color.BLUE,joined.getPixel(40,240))
            assertEquals(Color.WHITE,joined.getPixel(450,280))
            joined.recycle()
        } finally { pdf.close() }
    }

    @Test fun oneFrameAcrossTwoPagesCreatesOneQuestion() = joinQuestion(Capture.ONE_BOX)
    @Test fun adjacentBoxesAfterTurningPageCreateOneQuestionWithoutEnteringContinuation() = joinQuestion(Capture.ADJACENT)
    @Test fun retainingFirstPartAllowsUndoAndReselectingSecondPart() = joinQuestion(Capture.MANUAL)

    private enum class Capture { ONE_BOX, ADJACENT, MANUAL }

    private fun joinQuestion(mode:Capture) {
        val nb=book("高等数学 · 导数")
        val page=nb.pages.first()
        page.items.add(TextItem("例 5　已知函数 f(x) = x² + 3x，",74f,779f,450f,17f,Color.BLACK))
        val next=Page(template=Template.BLANK,width=600f,height=840f,bgColor=0xffeef7f6.toInt())
        next.items.add(TextItem("求曲线在 x = 2 处的切线方程。",74f,24f,450f,17f,Color.BLACK))
        nb.pages.add(next)
        Repo.saveNotebook(nb)
        val controller=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=controller.get()
        fun idle()=Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        fun await(check:()->Boolean) {
            repeat(400) {
                idle()
                if(check()) return
                Thread.sleep(10)
            }
            error("等待跨页摘录超时")
        }
        fun all(v:View):List<View> = listOf(v) + if(v is ViewGroup)
            (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
        fun capture(v:View,name:String) {
            val dir=System.getenv("INKNOTE_PREVIEW_DIR") ?: return
            val bmp=Bitmap.createBitmap(v.width,v.height,Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            File(dir,"cross-$name.png").outputStream().use { Exporter.writePng(bmp,it) }
            bmp.recycle()
        }
        StudyCapture.reader(a,Study.scan(Study.Kind.WRONG),nb,null)
        idle()
        val root=ShadowDialog.getLatestDialog().window!!.decorView
        val cv=all(root).filterIsInstance<InkCanvasView>().single()
        fun click(label:String) {
            val button=all(root).filterIsInstance<TextView>().single { it.text==label }
            assertTrue(button.performClick())
            idle()
        }
        fun select(top:Float,bottom:Float) {
            fun send(action:Int,x:Float,y:Float) {
                val t=android.os.SystemClock.uptimeMillis()
                val e=MotionEvent.obtain(t,t,action,x,y,0)
                cv.dispatchTouchEvent(e)
                e.recycle()
                idle()
            }
            val x=cv.width/2f
            send(MotionEvent.ACTION_DOWN,x-244f*cv.scale,top)
            send(MotionEvent.ACTION_MOVE,x+244f*cv.scale,bottom)
            send(MotionEvent.ACTION_UP,x+244f*cv.scale,bottom)
        }
        fun first() {
            cv.restorePosition(InkCanvasView.ViewPosition(page.id,300f,849f,1f))
            idle()
            select(cv.height/2f-94f*cv.scale,cv.height/2f+(if(mode==Capture.ONE_BOX) 94 else -16)*cv.scale)
        }
        fun preview():android.app.AlertDialog {
            click("预览错题")
            await { ShadowAlertDialog.getLatestAlertDialog()?.let {
                it.isShowing && it.getButton(-1)?.isEnabled==true
            }==true }
            return ShadowAlertDialog.getLatestAlertDialog()
        }
        first()
        if(mode==Capture.MANUAL) {
            click("跨页续选")
            assertEquals(1,cv.currentPageIndex())
            click("撤回首段")
            assertEquals(0,cv.currentPageIndex())
            first()
            click("跨页续选")
            select(20f,170f)
            capture(root,"continuation")
            val back=preview().getButton(-2)
            assertEquals("重选第二段",back.text.toString())
            back.performClick()
            idle()
            assertTrue(Study.scan(Study.Kind.WRONG).workbooks.isEmpty())
            select(24f,143f)
        } else {
            if(mode==Capture.ADJACENT) {
                click("下一页")
                select(20f,170f)
                assertTrue(cv.cropStatus!!.separate)
                click("只留本段")
                assertEquals(1,cv.cropStatus!!.first)
                first()
                assertTrue(cv.cropStatus!!.separate)
                capture(root,"adjacent")
                val adjust=preview().getButton(-2)
                assertEquals("调整选框",adjust.text.toString())
                adjust.performClick()
                idle()
                assertTrue(cv.cropStatus!!.separate)
            } else capture(root,"selection")
            val labels=all(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }
            assertTrue(labels.contains("已自动拼接 · 第 1、2 页"))
            assertFalse(labels.contains("跨页续选"))
        }
        val dialog=preview()
        if(mode==Capture.ONE_BOX) capture(dialog.window!!.decorView,"preview")
        dialog.getButton(-1).performClick()
        await { ShadowAlertDialog.getLatestAlertDialog()?.isShowing!=true &&
            Study.scan(Study.Kind.WRONG).workbooks.containsKey(nb.id) }
        val deck=Study.scan(Study.Kind.WRONG)
        val card=deck.wrongDeck().single()
        assertEquals(1,Repo.loadNotebook(deck.workbooks.getValue(nb.id))!!.pages.size)
        val ref=checkNotNull(card.captureSource)
        assertEquals(page.id,ref.getString("page"))
        assertEquals(listOf(page.id,next.id),Knowledge.sourceParts(ref).map { it.getString("page") })
        val bitmap=checkNotNull(Study.picture(card,false,true))
        assertEquals(Color.WHITE,bitmap.getPixel(4,8))
        assertEquals(next.bgColor,bitmap.getPixel(4,bitmap.height-8))
        bitmap.recycle()
        assertTrue(Repo.loadNotebook(nb.id)!!.pages.all { it.items.single() is TextItem })
        var chosen:JSONObject?=null
        Knowledge.chooseSource(a,ref) { chosen=it }
        idle()
        val list=ShadowAlertDialog.getLatestAlertDialog().listView
        assertEquals(2,list.count)
        assertTrue(list.performItemClick(list.adapter.getView(1,null,list),1,1L))
        assertEquals(next.id,chosen?.getString("page"))
        assertFalse(checkNotNull(chosen).has("parts"))
        controller.pause().stop().destroy()
    }

    @Test fun studyShelfBenchmark() {
        org.junit.Assume.assumeTrue(System.getenv("INKNOTE_BENCH")=="1")
        val ids=List(24) { n ->
            val nb=book("课堂 $n")
            nb.pages.clear()
            repeat(12) { p ->
                val page=Page()
                repeat(50) {
                    page.items.add(Stroke(StrokeKind.PEN,Color.BLUE,2f,
                        FloatArray(60) { (it%8).toFloat() }))
                }
                page.items.add(TextItem("章节 $p",10f,20f,400f,15f,Color.BLACK).apply {
                    meta=Study.update(JSONObject(),Study.Kind.REVIEW,JSONObject().put("question","题目 $n-$p"))
                })
                nb.pages.add(page)
            }
            Repo.saveNotebook(nb)
            nb.id
        }
        fun median(block:()->Unit):Double {
            repeat(3) { block() }
            return List(11) { kotlin.system.measureNanoTime { block() } }.sorted()[5]/1e6
        }
        val scan=median { assertEquals(288,Study.scan(Study.Kind.REVIEW).cards.size) }
        val read=median { assertEquals(288,ids.sumOf { Repo.loadIndex(it)!!.pages.size }) }
        println("BENCH study repeated scan=$scan ms, read indexes=$read ms")
    }
    @Test fun schedulesKeepExistingRulesAndRecordTheLastRating() {
        val data=JSONObject().put("interval",10)
        assertEquals(listOf(0,1,20,40),(0..3).map { ReviewSheet.interval(data,it) })
        ReviewSheet.grade(data,0,1234L)
        assertEquals(601234L,data.optLong("due"))
        assertEquals(0,data.optInt("lastGrade"))
        assertEquals(1234L,data.optLong("lastReviewedAt"))
        ReviewSheet.grade(data,2,1000L)
        assertEquals(2,data.optInt("interval"))
        data.put("interval",172)
        ReviewSheet.grade(data,3,1000L)
        assertEquals(365,data.optInt("interval"))
        assertEquals(1000L+365L*86400000L,data.getLong("due"))
    }

    @Test fun cacheDoesNotLeakStudyEditsOrMissSameSizedSaves() {
        val nb=book()
        val item=TextItem("题目",20f,30f,180f,14f,Color.BLACK)
        nb.pages.first().items.add(item)
        fun save(name:String) {
            item.meta=Study.update(JSONObject(),Study.Kind.REVIEW,JSONObject().put("question",name))
            Repo.saveNotebook(nb)
        }
        fun current()=Study.scan(Study.Kind.REVIEW).cards.single().data
        save("甲")
        val index=Repo.loadIndex(nb.id)
        assertSame(index,Repo.loadIndex(nb.id))
        current().put("question","临时编辑")
        assertEquals("甲",current().getString("question"))
        save("乙")
        assertNotSame(index,Repo.loadIndex(nb.id))
        assertEquals("乙",current().getString("question"))
        val saved=Repo.loadIndex(nb.id)
        Repo.reload()
        assertNotSame(saved,Repo.loadIndex(nb.id))
        Repo.moveToTrash(listOf(nb.id))
        assertTrue(Study.scan(Study.Kind.REVIEW).cards.isEmpty())
        Repo.restoreFromTrash(listOf(nb.id))
        assertEquals("乙",current().getString("question"))
    }

    @Test fun archivedQuestionsRetainPromptsInWorkbookOrderWithOnlyRealSolutions() {
        val source=book()
        for(title in listOf("甲","乙")) {
            source.pages.first().items.add(TextItem(title,15f,22f,140f,15f,Color.BLUE).apply {
                meta=Study.update(JSONObject(),Study.Kind.WRONG,JSONObject().put("question",title))
            })
        }
        Repo.saveNotebook(source)
        val wb=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),source.id).book
        wb.pages.reverse()
        for(p in wb.pages) {
            val state=JSONObject(p.layerState)
            state.getJSONObject("layers").put(SolutionSheet.LAYER,JSONObject().put("hidden",true))
            p.layerState=state.toString()
        }
        wb.pages.first().items.add(Stroke(StrokeKind.PEN,Color.BLUE,2f,
            floatArrayOf(10f,12f,1f,35f,24f,1f)).apply { layer=SolutionSheet.LAYER })
        Repo.saveNotebook(wb)
        Repo.moveToTrash(listOf(source.id))
        val shelf=Study.scan(Study.Kind.WRONG)
        val questions=shelf.questions.getValue(source.id)
        assertEquals(listOf("乙","甲"),questions.map { it.title })
        assertEquals(listOf(true,false),questions.map { it.hasSolution })
        assertEquals(2,shelf.wrongDeck().size)
        for(c in shelf.wrongDeck()) checkNotNull(Study.picture(c,false,true)).recycle()
        checkNotNull(Study.solution(questions.first().card)).recycle()
        Repo.restoreFromTrash(listOf(source.id))
        assertEquals(2,Study.scan(Study.Kind.WRONG).wrongDeck().size)
    }
}
