package com.inknote.app

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.inknote.app.data.Exporter
import com.inknote.app.data.Repo
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.model.Page
import com.inknote.app.model.Template
import com.inknote.app.ui.EditorActivity
import com.inknote.app.ui.LibraryActivity
import com.inknote.app.ui.PageOverviewDialog
import com.inknote.app.ui.Palette
import com.inknote.app.ui.Themes
import com.inknote.app.ui.StudioTheme
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShelfOverviewTest {
    private fun views(root: View): List<View> = listOf(root) + if (root is ViewGroup)
        (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else emptyList()

    private fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idleFor(48, java.util.concurrent.TimeUnit.MILLISECONDS)

    private fun click(root: View, label: String) {
        assertTrue(views(root).first {
            it.isShown && (it.contentDescription == label || it is TextView && it.text == label)
        }.performClick())
        idle()
    }

    private fun book() = Repo.createNotebook("章节笔记", null, Color.BLUE, Template.BLANK, Color.CYAN, 600f, 840f)

    @Test fun overviewOpensAtCurrentPageAndKeepsTheBrowsingPositionAcrossTabs() {
        val nb = Repo.loadNotebook(book().id)!!
        repeat(119) { nb.pages.add(Page(bookmarked = it == 3 || it == 50)) }
        Repo.saveNotebook(nb)
        val host = Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, nb.id)).setup()
        idle()
        val editor = host.get().window.decorView
        val canvas = views(editor).filterIsInstance<InkCanvasView>().single()
        canvas.scrollToPage(93)
        idle()
        assertEquals(93, canvas.currentPageIndex())
        assertTrue(views(editor).single { it.isShown && it.contentDescription == "页面总览，当前 94 / 120，长按跳转页码" }.performClick())
        idle()
        val dialog = ShadowDialog.getLatestDialog() as PageOverviewDialog
        val root = dialog.window!!.decorView
        val grid = views(root).filterIsInstance<RecyclerView>().single()
        val layout = grid.layoutManager as GridLayoutManager
        fun assertVisible(index: Int) {
            val range = layout.findFirstVisibleItemPosition()..layout.findLastVisibleItemPosition()
            assertTrue("Expected $index in $range, pages=${layout.itemCount}, height=${grid.height}, current=${canvas.currentPageIndex()}", index in range)
        }
        assertVisible(93)
        val jump = views(root).filterIsInstance<android.widget.EditText>().single { it.contentDescription == "目标页码" }
        assertEquals("94",jump.text.toString())
        val first = layout.findFirstVisibleItemPosition()
        click(root, "多选")
        assertFalse(jump.isShown)
        assertEquals(first, layout.findFirstVisibleItemPosition())
        assertVisible(93)
        click(root, "取消多选")
        assertTrue(jump.isShown)
        assertEquals(first, layout.findFirstVisibleItemPosition())
        layout.scrollToPositionWithOffset(30, -24)
        idle()
        val anchor = layout.findFirstVisibleItemPosition()
        val top = layout.findViewByPosition(anchor)!!.top
        click(root, "多选")
        assertEquals(anchor, layout.findFirstVisibleItemPosition())
        assertEquals(top, layout.findViewByPosition(anchor)!!.top)
        click(root, "取消多选")
        assertEquals(anchor, layout.findFirstVisibleItemPosition())
        assertEquals(top, layout.findViewByPosition(anchor)!!.top)
        click(root, "书签大纲 (2)")
        assertEquals(2, grid.adapter!!.itemCount)
        click(root, "全部页面")
        assertEquals(anchor, layout.findFirstVisibleItemPosition())
        assertEquals(top, layout.findViewByPosition(anchor)!!.top)
        click(root, "全部页面")
        assertVisible(93)
        click(root, "新增一页")
        assertEquals(120, canvas.currentPageIndex())
        assertVisible(120)
        assertEquals("121", jump.text.toString())
        click(root, "书签大纲 (2)")
        jump.setText("120")
        jump.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_GO)
        idle()
        assertFalse(dialog.isShowing)
        assertEquals(119, canvas.currentPageIndex())
        host.pause().stop().destroy()
    }

    @Test @Config(qualifiers="w360dp-h720dp-port-mdpi")
    fun narrowOverviewAllowsJumpWithoutHidingTabsOrEditingCommands() {
        val nb = Repo.loadNotebook(book().id)!!
        repeat(11) { nb.pages.add(Page()) }
        Repo.saveNotebook(nb)
        val host = Robolectric.buildActivity(EditorActivity::class.java,
            Intent(App.instance, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, nb.id)).setup()
        try {
            idle()
            val editor = host.get().window.decorView
            click(editor, "页面总览，当前 1 / 12，长按跳转页码")
            val dialog = ShadowDialog.getLatestDialog() as PageOverviewDialog
            val root = dialog.window!!.decorView
            val input = views(root).filterIsInstance<android.widget.EditText>().single()
            val tabs = views(root).filterIsInstance<TextView>().single { it.text == "书签" }
            val go = views(root).filterIsInstance<TextView>().single { it.text == "跳转" }
            val a = IntArray(2)
            val b = IntArray(2)
            tabs.getLocationInWindow(a)
            go.getLocationInWindow(b)
            assertTrue(a[1] + tabs.height <= b[1])
            assertTrue(b[0] + go.width <= root.width)
            input.setText("12")
            click(root, "跳转")
            assertFalse(dialog.isShowing)
            assertEquals(11, views(editor).filterIsInstance<InkCanvasView>().single().currentPageIndex())
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test fun themeUsesFirstPageWhenSavedCoverIsMissing() {
        val old = Palette.current
        val oldTheme = Themes.current
        val theme = StudioTheme.presets.first { it.scene == "comet" }
        Palette.choose(theme.palette(),theme)
        val nb = Repo.loadNotebook(book().id)!!
        nb.pages.add(Page(bgColor=Color.MAGENTA))
        Repo.saveNotebook(nb)
        assertFalse(Repo.coverFile(nb.id).exists())
        val host = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        try {
            idle()
            val grid = views(host.get().window.decorView).filterIsInstance<RecyclerView>().single()
            val cell = grid.findViewHolderForAdapterPosition(0)!!.itemView
            val thumb = views(cell).filterIsInstance<ImageView>().first { it.tag != null }
            for (i in 0..150) {
                idle()
                if (thumb.drawable is BitmapDrawable) break
                Thread.sleep(10)
            }
            val bmp = (thumb.drawable as BitmapDrawable).bitmap
            assertEquals(Color.CYAN, bmp.getPixel(bmp.width/2, bmp.height/2))
            assertTrue(thumb.width < thumb.height)
            assertEquals(2, Repo.loadNotebook(nb.id)!!.pages.size)
        } finally {
            host.pause().stop().destroy()
            Palette.choose(old,oldTheme)
        }
    }

    @Test fun markdownCoverShowsReadableTextBelowBadgeWithoutChangingSource() {
        val source = "# 章节标题\n\n**第一节** 内容\n\n---\n\n|章节|页码|\n|---|---|\n|第二节|4|"
        val entry = Repo.createMarkdown("测试文档", null, source)
        val host = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        try {
            idle()
            val root = host.get().window.decorView
            val grid = views(root).filterIsInstance<RecyclerView>().single()
            val item = grid.findViewHolderForAdapterPosition(0)!!.itemView
            val labels = views(item).filterIsInstance<TextView>()
            val badge = labels.first { it.text == "MD" }
            val preview = labels.first { it.tag == "${entry.id}_${entry.modified}" }
            for (i in 0..100) {
                idle()
                if (preview.text.contains("第一节")) break
                Thread.sleep(10)
            }
            val text = preview.text.toString()
            assertTrue(text, text.contains("章节标题") && text.contains("第一节"))
            assertTrue(text, text.contains("第二节"))
            assertFalse(text, listOf("#", "**", "---").any { it in text })
            assertTrue(badge.bottom <= preview.top)
            assertEquals(source, Repo.mdFile(entry.id).readText())
        } finally {
            host.pause().stop().destroy()
        }
    }

    @Test @Config(qualifiers = "w360dp-h720dp-port-mdpi")
    fun selectingShelfEntriesKeepsCoversAndTheDoneButtonInPlace() {
        val entry = book()
        Exporter.saveCover(entry.id, Repo.loadNotebook(entry.id)!!.pages.first(), Repo.notebookDir(entry.id))
        val host = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        val root = host.get().window.decorView
        val grid = views(root).filterIsInstance<RecyclerView>().single()
        val item = grid.findViewHolderForAdapterPosition(0)!!.itemView
        val card = views(item).filterIsInstance<FrameLayout>().first { it.isClickable }
        val thumb = views(card).filterIsInstance<ImageView>().first { it.tag != null }
        for (i in 0..200) {
            idle()
            if (thumb.drawable is BitmapDrawable) break
            Thread.sleep(10)
        }
        val cover = thumb.drawable as BitmapDrawable
        assertEquals(Color.CYAN, cover.bitmap.getPixel(100, 100))
        var resets = 0
        grid.adapter!!.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() { resets++ }
        })
        click(root, "选择")
        assertTrue(card.performClick())
        idle()
        assertTrue(card.isSelected)
        assertNotNull(card.foreground)
        val done = views(root).filterIsInstance<TextView>().first { it.isShown && it.text == "完成" }
        val position = IntArray(2)
        done.getLocationInWindow(position)
        assertTrue(position[0] >= 0 && position[0] + done.width <= root.width)
        click(root, "完成")
        assertFalse(card.isSelected)
        assertNull(card.foreground)
        assertSame(cover, thumb.drawable)
        assertEquals(0, resets)
        host.pause().stop().destroy()
    }
}
