package com.inknote.app

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import com.inknote.app.data.Repo
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.model.*
import com.inknote.app.ui.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=App::class,qualifiers="w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ExplanationFlowTest {
    private fun book(name:String)=Repo.loadNotebook(
        Repo.createNotebook(name,null,0,Template.BLANK,-1,600f,840f).id)!!
    private fun all(view:View):List<View> = listOf(view)+if(view is ViewGroup)
        (0 until view.childCount).flatMap { all(view.getChildAt(it)) } else emptyList()
    private fun views(dialog:AlertDialog)=all(dialog.window!!.decorView)
    private fun idle()=Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    private fun waitFor(done:()->Boolean) {
        repeat(400) {
            idle()
            if(done()) return
            Thread.sleep(10)
        }
        error("等待解析操作超时")
    }
    private fun dialog():AlertDialog {
        idle()
        return ShadowAlertDialog.getLatestAlertDialog()
    }
    private fun workbook():Pair<Notebook,Study.Shelf> {
        val source=book("高数")
        for(i in 1..3) source.pages.single().items.add(TextItem("习题 $i",34f,i*76f,240f,15f,Color.BLACK).apply {
            meta=Study.update(JSONObject(),Study.Kind.WRONG,JSONObject().put("question","习题 $i")
                .put("answer",if(i==2) "已填写" else ""))
        })
        Repo.saveNotebook(source)
        val wb=WrongBooks.prepare(Study.scan(Study.Kind.WRONG),source.id).book
        return wb to Study.scan(Study.Kind.WRONG)
    }

    @Test fun sourceRowsFindEitherPageAfterMovingAndDistinguishCollectionPage() {
        val original=book("教材")
        repeat(39) { original.pages.add(Page()) }
        fun ref(i:Int)=Knowledge.ref(original.id,original.pages[i-1].id).put("pageNumber",i)
        val src=ref(38).put("parts",JSONArray().put(ref(38)).put(ref(39)))
        original.pages.add(0,Page())
        Repo.saveNotebook(original)
        val dest=book("收集")
        repeat(5) { dest.pages.add(Page()) }
        dest.pages.last().items.add(ImageItem("abc.png",RectF(0f,0f,100f,40f)).apply {
            meta=JSONObject().put("source",src).toString()
        })
        Repo.saveNotebook(dest)
        val excerpt=Study.scan(Study.Kind.WRONG).excerpts.single()
        assertEquals("教材 · 第 39 页、第 40 页",excerpt.sourceLabel)
        assertEquals("收集 · 第 6 页",excerpt.title)
        val host=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        Study.pickExcerpt(host.get(),"选择题目摘录",listOf(excerpt)) {}
        val shown=dialog()
        val field=views(shown).filterIsInstance<EditText>().single()
        for(term in listOf("第39页","第 40 页","收集")) {
            field.setText(term)
            idle()
            assertEquals(1,shown.listView.count)
        }
        field.setText("第38页")
        assertEquals(0,shown.listView.count)
        shown.dismiss()
        host.pause().stop().destroy()
        assertTrue(ExcerptLocations().label(src).contains("摘录时第 38 页"))
    }

    @Test fun rememberedPositionUsesStablePageIdOrLocalPdfIndexAndKeepsZoom() {
        val nb=book("答案册")
        nb.pages.add(Page())
        val pos=InkCanvasView.ViewPosition(nb.pages[1].id,175f,275f,2.5f)
        val saved=StudyCapture.Reading(nb.id,nb.title,null,1,pos)
        nb.pages.add(0,Page())
        assertEquals(2,saved.page(nb))
        assertEquals(pos,saved.anchor(nb,2))
        nb.pages.removeAt(2)
        assertNull(saved.anchor(nb,1))
        val local=saved.copy(local=Uri.parse("content://docs/answers.pdf"))
        assertEquals(1,local.page(nb))
        assertEquals(pos.copy(pageId=nb.pages[1].id),local.anchor(nb,1))
        assertEquals(0,nb.lastPage)
    }

    @Test fun saveNextFollowsFilteredDirectoryAndProtectsChangedDraft() {
        val (_,shelf)=workbook()
        val host=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        StudyDirectory.questions(host.get(),shelf,initial="待补解析")
        val list=dialog()
        views(list).filterIsInstance<TextView>().first { it.text=="补解析" }.performClick()
        val first=dialog()
        views(first).filterIsInstance<EditText>().first().setText("第一题答案")
        assertEquals("保存并补下一题",first.getButton(-3).text)
        first.getButton(-3).performClick()
        waitFor { !first.isShowing }
        val third=dialog()
        assertEquals(1,list.listView.count)
        assertTrue(views(third).filterIsInstance<TextView>().any { it.text.contains("习题 3") })
        val answer=views(third).filterIsInstance<EditText>().first()
        answer.setText("草稿")
        third.getButton(-2).performClick()
        val guard=dialog()
        assertEquals("继续编辑",guard.getButton(-2).text)
        guard.getButton(-2).performClick()
        idle()
        assertTrue(third.isShowing)
        assertEquals("草稿",answer.text.toString())
        third.getButton(-2).performClick()
        dialog().getButton(-3).performClick()
        idle()
        assertFalse(third.isShowing)
        assertEquals(listOf("第一题答案","已填写",""),Study.scan(Study.Kind.WRONG).wrongDeck().map { it.data.optString("answer") })
        list.dismiss()
        host.pause().stop().destroy()
    }

    @Test fun workbookShowsOriginalWithoutLosingCurrentPractice() {
        val (wb,shelf)=workbook()
        val host=Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,wb.id)).setup()
        val a=host.get()
        idle()
        val cv=all(a.window.decorView).filterIsInstance<InkCanvasView>().single()
        cv.scrollToPage(1)
        val answer=TextItem("临时解法",20f,480f,180f,14f,Color.BLACK)
        assertTrue(cv.putText(1,null,answer))
        ReviewSource.question(a,cv.notebook!!.pages[1])
        waitFor { ShadowAlertDialog.getLatestAlertDialog()?.getButton(-1)?.text=="返回错题" }
        val source=dialog()
        val ref=views(source).filterIsInstance<InkCanvasView>().single()
        assertTrue(ref.readOnly)
        assertEquals(shelf.questions.keys.single(),ref.notebook!!.id)
        source.getButton(-1).performClick()
        idle()
        assertEquals(1,cv.currentPageIndex())
        assertTrue(cv.notebook!!.pages[1].items.contains(answer))
        assertTrue(cv.undo.canUndo)
        host.pause().stop().destroy()
    }

    @Test fun directoryImagesRemainOneRecoverableEditAboveEarlierWorkbookChanges() {
        val (wb,shelf)=workbook()
        val q=shelf.questions.values.single().first()
        val host=Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance,EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID,wb.id)).setup()
        val a=host.get()
        idle()
        val cv=all(a.window.decorView).filterIsInstance<InkCanvasView>().single()
        val page=cv.notebook!!.pages.first()
        val initial=page.items.toList()
        val answer=TextItem("我的练习",20f,480f,180f,14f,Color.BLACK)
        assertTrue(cv.putText(0,null,answer))
        val practice=page.items.toList()
        val clips=List(2) { WrongBooks.Clip.stage(a,Bitmap.createBitmap(100,60,Bitmap.Config.ARGB_8888)) }
        var saved=false
        WrongBooks.saveExplanation(a,q,"","",clips,failed={ fail() }) { saved=true }
        waitFor { saved }
        clips.forEach { it.file.delete() }
        val files=page.items.filterIsInstance<ImageItem>().filter { it.layer==SolutionSheet.LAYER }.map { it.fileName }
        assertEquals(2,files.size)
        cv.undoAction()
        assertEquals(practice,page.items)
        cv.undoAction()
        assertEquals(initial,page.items)
        cv.redoAction()
        assertEquals(practice,page.items)
        cv.redoAction()
        assertEquals(files,page.items.filterIsInstance<ImageItem>().filter { it.layer==SolutionSheet.LAYER }.map { it.fileName })
        assertFalse(page.visibleItems().any { it.layer==SolutionSheet.LAYER })
        host.pause().stop().destroy()
        val reloaded=Repo.loadNotebook(wb.id)!!.pages.first()
        assertEquals(files,reloaded.items.filterIsInstance<ImageItem>().filter { it.layer==SolutionSheet.LAYER }.map { it.fileName })
        assertTrue(files.all { File(Repo.notebookDir(wb.id),it).isFile })
    }

    @Test fun failedBatchRetainsDraftAndRetrySavesOrderedSeparateImagesExactlyOnce() {
        val (wb,shelf)=workbook()
        val q=shelf.questions.values.single().first()
        val host=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=host.get()
        fun clip(color:Int)=WrongBooks.Clip.stage(a,Bitmap.createBitmap(100,60,Bitmap.Config.ARGB_8888).apply { eraseColor(color) })
        val red=clip(Color.RED)
        val broken=clip(Color.BLUE)
        broken.file.delete()
        var failed=false
        WrongBooks.saveExplanation(a,q,"新答案","",listOf(red,broken),failed={ failed=true }) { fail() }
        waitFor { failed }
        assertTrue(red.file.isFile)
        val dir=Repo.notebookDir(wb.id)
        assertTrue(dir.listFiles().orEmpty().none { it.name.startsWith("solution_") })
        assertFalse(Study.scan(Study.Kind.WRONG).questions.values.single().first().hasSolution)
        val blue=clip(Color.BLUE)
        var done=false
        WrongBooks.saveExplanation(a,q,"新答案","",listOf(blue,red)) { done=true }
        waitFor { done }
        red.file.delete()
        blue.file.delete()
        val page=Repo.loadNotebook(wb.id)!!.pages.first()
        val images=page.items.filterIsInstance<ImageItem>().filter { it.layer==SolutionSheet.LAYER }
        assertEquals(2,images.size)
        assertTrue(images[0].rect.bottom<images[1].rect.top)
        assertEquals(listOf(Color.BLUE,Color.RED),images.map {
            BitmapFactory.decodeFile(File(dir,it.fileName).absolutePath).getPixel(5,5)
        })
        assertTrue(page.visibleItems().none { it.layer==SolutionSheet.LAYER })
        val cv=InkCanvasView(a)
        val drawing=SolutionSheet.drawing(page)
        cv.setDocument(Notebook(newId(),"解析",arrayListOf(drawing)),dir,null)
        cv.layout(0,0,600,800)
        assertTrue(cv.appendSheetImage(images[0].fileName,100,130))
        assertTrue(drawing.items.last().bounds.top>images.last().rect.bottom)
        assertTrue(drawing.items.last().bounds.bottom<drawing.height)
        cv.undoAction()
        assertEquals(2,drawing.items.size)
        host.pause().stop().destroy()
    }
}
