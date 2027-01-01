package com.inknote.app

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.inknote.app.data.Repo
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.model.*
import com.inknote.app.ui.*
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],application=App::class,qualifiers="w1120dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReviewRoundTest {
    private fun deck(size:Int):List<Study.Card> {
        val id=Repo.createNotebook("教材",null,Color.GRAY,Template.BLANK,-1,600f,840f).id
        val nb=Repo.loadNotebook(id)!!
        repeat(size) { n ->
            val data=JSONObject().put("question","第${n+1}张").put("answer","解法${n+1}")
            if(n==0) ReviewSheet.grade(data,2,1000L)
            nb.pages.first().items.add(TextItem("问题${n+1}",20f,30f+n*40f,450f,18f,Color.BLACK).apply {
                meta=Study.update(JSONObject(),Study.Kind.REVIEW,data)
            })
        }
        Repo.saveNotebook(nb)
        return Study.scan(Study.Kind.REVIEW).cards.filter { it.book==id }
    }

    private fun idle()=Shadows.shadowOf(Looper.getMainLooper()).idle()
    private fun views(v:View):List<View> = listOf(v) + if(v is ViewGroup)
        (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun AlertDialog.children()=views(window!!.decorView)
    private fun AlertDialog.button(label:String)=children().firstOrNull {
        it.isShown && ((it is TextView && it.text==label) || it.contentDescription==label)
    }
    private fun dialog(label:String):AlertDialog {
        repeat(400) {
            idle()
            val d=ShadowAlertDialog.getLatestAlertDialog()
            if(d!=null && d.isShowing && d.button(label)!=null) return d
            Thread.sleep(10)
        }
        error("未显示 $label")
    }
    private fun AlertDialog.click(label:String) {
        assertTrue(checkNotNull(button(label)) { "未找到 $label" }.performClick())
        idle()
    }
    private fun AlertDialog.canvas()=children().filterIsInstance<InkCanvasView>().single()

    @Test fun undoRestoresPriorScheduleAndPreservesTheNextCardsDraft() {
        val cards=deck(2)
        val prior=ReviewRound.schedule(cards.first().data)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        Study.practiceDeck(c.get(),cards) {}
        val one=dialog("第1张")
        one.click("翻面看答案")
        one.click("简单")
        val two=dialog("第2张")
        two.click("文字")
        assertTrue(two.canvas().putText(0,null,TextItem("已填写",40f,45f,120f,20f,Color.BLUE)))
        two.click("查看原文")
        val source=dialog("返回复习")
        assertTrue(source.canvas().readOnly)
        assertTrue(source.canvas().height>0)
        source.click("返回复习")
        assertTrue(two.isShowing)
        two.click("撤销上次评分")
        val undone=dialog("第1张")
        assertEquals(prior,ReviewRound.schedule(cards.first().data))
        assertEquals(prior,ReviewRound.schedule(Study.scan(Study.Kind.REVIEW).cards.first().data))
        undone.click("困难")
        val resumed=dialog("第2张")
        val answers=resumed.canvas().notebook!!.pages.single().items.filterIsInstance<TextItem>()
        assertEquals("已填写",answers.single().text)
        resumed.click("翻面看答案")
        resumed.click("一般")
        dialog("本轮已评 2 / 2 张").click("撤销上次评分")
        val last=dialog("第2张")
        assertTrue(ReviewRound.schedule(cards.last().data).isEmpty())
        assertTrue(ReviewRound.schedule(Study.scan(Study.Kind.REVIEW).cards.last().data).isEmpty())
        last.click("简单")
        dialog("再练需巩固的 1 张").click("完成")
        assertEquals(listOf(1,3),cards.map { it.data.getInt("lastGrade") })
        c.pause().stop().destroy()
    }

    @Test fun failedSummaryUndoCanRetryWithoutFinishingTwice() {
        val cards=deck(2)
        val ids=listOf(cards.last().book)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        var finished=0
        Study.practiceDeck(c.get(),cards) { finished++ }
        for(label in listOf("第1张","第2张")) {
            val d=dialog(label)
            d.click("翻面看答案")
            d.click("一般")
        }
        val summary=dialog("本轮已评 2 / 2 张")
        Repo.moveToTrash(ids)
        summary.click("撤销上次评分")
        val retry=dialog("撤销上次评分")
        assertNotSame(summary,retry)
        assertEquals(1,finished)
        assertEquals(2,cards.last().data.getInt("lastGrade"))
        Repo.restoreFromTrash(ids)
        retry.click("撤销上次评分")
        val reopened=dialog("第2张")
        assertTrue(ReviewRound.schedule(cards.last().data).isEmpty())
        assertTrue(ReviewRound.schedule(Study.scan(Study.Kind.REVIEW).cards.last().data).isEmpty())
        reopened.click("退出复习")
        c.pause().stop().destroy()
    }

    @Test fun undoDoesNotOverwriteAReplacementGrade() {
        val cards=deck(2)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        Study.practiceDeck(c.get(),cards) {}
        val first=dialog("第1张")
        first.click("翻面看答案")
        first.click("简单")
        val next=dialog("第2张")
        Repo.updateStoredBook(cards.first().book) { book ->
            val item=book.pages.first().items.first()
            val meta=JSONObject(item.meta)
            ReviewSheet.grade(meta.getJSONObject(Study.Kind.REVIEW.key),1,2000L)
            item.meta=meta.toString()
            true
        }
        next.click("撤销上次评分")
        val reopened=dialog("第2张")
        assertNull(reopened.button("撤销上次评分"))
        assertEquals(1,Study.scan(Study.Kind.REVIEW).cards.first().data.getInt("lastGrade"))
        reopened.click("退出复习")
        c.pause().stop().destroy()
    }

    @Test fun resumePreservesFilteredOrderSkipsAndIgnoresRemovedCards() {
        val cards=deck(4)
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val a=c.get()
        Study.practiceDeck(a,listOf(cards[2],cards[1],cards[3])) {}
        dialog("第3张").click("跳过")
        dialog("第2张").click("退出复习")
        val smaller=ReviewRound.resume(a,listOf(cards[2],cards[3]))!!
        assertEquals(2,smaller.position)
        assertEquals(2,smaller.size)
        val saved=ReviewRound.resume(a,Study.scan(Study.Kind.REVIEW).cards)!!
        assertEquals(2,saved.position)
        assertEquals(3,saved.size)
        saved.start(a) {}
        for(label in listOf("第2张","第4张")) {
            val current=dialog(label)
            current.click("翻面看答案")
            current.click("简单")
        }
        val summary=dialog("本轮已评 2 / 3 张")
        assertNull(ReviewRound.resume(a,cards))
        summary.click("再看跳过的 1 张")
        dialog("第3张").click("退出复习")
        assertFalse(Study.scan(Study.Kind.REVIEW).cards[2].data.has("lastGrade"))
        c.pause().stop().destroy()
    }

    @Test fun zoomBorrowsThePreviewBitmapAndReleasesItWhenClosed() {
        val c=Robolectric.buildActivity(LibraryActivity::class.java).setup()
        val bitmap=Bitmap.createBitmap(220,700,Bitmap.Config.ARGB_8888)
        ExcerptPreview.zoom(c.get(),bitmap)
        val viewer=dialog("返回")
        val picture=viewer.children().filterIsInstance<ExcerptPreview.Picture>().single()
        assertTrue(picture.height>0)
        assertSame(bitmap,picture.image)
        viewer.click("返回")
        assertNull(picture.image)
        assertFalse(bitmap.isRecycled)
        bitmap.recycle()
        c.pause().stop().destroy()
    }
}
