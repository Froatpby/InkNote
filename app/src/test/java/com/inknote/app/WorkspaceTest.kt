package com.inknote.app

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import com.inknote.app.data.Repo
import com.inknote.app.model.*
import com.inknote.app.ink.InkCanvasView
import com.inknote.app.ui.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk=[34], application=App::class, qualifiers="w1280dp-h800dp-land-mdpi")
class WorkspaceTest {
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup)
        (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
    private fun idle() = Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    private fun capture(v: View, name: String) {
        val target = System.getenv("INKNOTE_PREVIEW_DIR") ?: return
        val bitmap = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bitmap))
        File(target, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
    private fun sample(): String {
        val id = Repo.createNotebook("高等数学 · 微积分", null, 0xff246e66.toInt(), Template.DOTTED, -1, 600f, 840f).id
        val book = Repo.loadNotebook(id)!!
        val ink = 0xff203b45.toInt()
        val teal = 0xff126d67.toInt()
        val items = book.pages.first().items
        fun line(value: String, y: Float, size: Float, color: Int) {
            items.add(TextItem(value, 56f, y, 485f, size, color))
        }
        line("第一章    函数与极限", 38f, 22f, ink)
        line("01     连续的定义", 98f, 16f, teal)
        line("设函数 f 在点 a 的某个邻域内有定义。", 136f, 14f, ink)
        line("当 x 趋近于 a 时，若 f(x) 的极限等于 f(a)，则称 f 在 a 处连续。", 162f, 14f, ink)
        items.add(Stroke(StrokeKind.HIGHLIGHTER,0x70ffe47c,14f,floatArrayOf(196f,173f,1f,343f,173f,1f)))
        line("02     判断步骤", 225f, 16f, teal)
        line("函数在该点有定义，极限存在，且两者相等。", 261f, 14f, ink)
        line("例    f(x) = x² 在 x = 2 处连续，极限与函数值均为 4。", 300f, 14f, ink)
        Repo.saveNotebook(book)
        return id
    }
    private fun open(id: String = sample()) = Robolectric.buildActivity(EditorActivity::class.java,
        Intent(App.instance, EditorActivity::class.java).putExtra(EditorActivity.EXTRA_NOTEBOOK_ID, id)).setup()
    private fun panel(a: EditorActivity) = EditorActivity::class.java.getDeclaredField("activePopup").run {
        isAccessible = true
        get(a) as PopupWindow
    }
    private fun text(v: View, name: String) = all(v).filterIsInstance<TextView>().first { it.isShown && it.text == name }
    private fun checkEditor(size: String) {
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        idle()
        capture(root, "editor-$size")
        val rack = all(root).filterIsInstance<PenRack>().single()
        assertEquals("书写工具应完整显示", 0, rack.getChildAt(0).width - rack.width)
        assertTrue(all(rack).filterIsInstance<ToolButtonView>().any { it.isShown && it.glyph == ToolGlyph.ERASER })
        assertTrue(all(rack).filterIsInstance<ToolButtonView>().first { it.glyph == ToolGlyph.CASE }.performClick())
        idle()
        val pens = panel(a)
        assertEquals(10, all(pens.contentView).filterIsInstance<ToolButtonView>().size)
        pens.dismiss()
        assertEquals(1, all(root).filterIsInstance<TextView>().count { it.isShown && it.text == "高等数学 · 微积分" })
        for (label in listOf("文件","插入","页面","阅读","学习","分屏")) {
            val entry = text(root, label)
            assertTrue(entry.width > 0)
            assertTrue(entry.performClick())
            idle()
            if (label == "分屏") break
            val pw = panel(a)
            assertTrue(pw.isShowing)
            if (label == "插入") capture(pw.contentView, "insert-$size")
            if (label == "页面") capture(pw.contentView, "page-$size")
            val items = all(pw.contentView).filterIsInstance<TextView>().map { it.text.toString() }
            assertFalse("PDF 批注汇总" in items)
            assertEquals(label=="插入", "插入空白" in items)
            assertEquals(label=="学习", "试卷练习" in items)
            assertEquals(label=="文件", "历史版本" in items)
            assertEquals(label=="页面", "删除当前页" in items)
            pw.dismiss()
            idle()
        }
        c.pause().stop().destroy()
    }
    @Test fun wideEditor() = checkEditor("wide")
    @Test @Config(qualifiers="w800dp-h1200dp-port-mdpi") fun portraitEditor() = checkEditor("portrait")
    @Test @Config(qualifiers="w360dp-h720dp-port-night-mdpi") fun narrowEditor() = checkEditor("narrow")
    private fun checkShelf(size: String) {
        Repo.createNotebook("物理实验记录", null, 0xff546e90.toInt(), Template.GRID, -1, 600f, 840f)
        Repo.createNotebook("概率论与数理统计", null, 0xffA05A49.toInt(), Template.LINED, -1, 600f, 840f)
        Repo.createFolder("本学期资料", null)
        sample()
        val c = Robolectric.buildActivity(LibraryActivity::class.java).setup()
        idle()
        val root = c.get().window.decorView
        capture(root, "shelf-$size")
        assertTrue(text(root, "选择").performClick())
        idle()
        assertTrue(text(root, "完成").performClick())
        c.pause().stop().destroy()
    }
    @Test fun selectedImageOnlyShowsRelevantActions() {
        val c = open()
        val root = c.get().window.decorView
        idle()
        val cv = all(root).filterIsInstance<InkCanvasView>().first()
        val file = File(Repo.notebookDir(cv.notebook!!.id), "selection.png")
        val img = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        file.outputStream().use { img.compress(Bitmap.CompressFormat.PNG,100,it) }
        img.recycle()
        cv.insertImage(file.name, 64, 48)
        idle()
        assertTrue(text(root, "裁剪与旋转").isShown)
        assertFalse(all(root).filterIsInstance<TextView>().any { it.text == "改色" && it.isShown })
        assertTrue(text(root,"资料").performClick())
        idle()
        val pw = panel(c.get())
        assertTrue(text(pw.contentView,"复制到系统剪贴板").isShown)
        assertFalse(all(pw.contentView).filterIsInstance<TextView>().any { it.text == "打开原文" })
        pw.dismiss()
        cv.clearSelection()
        idle()
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text == "资料" })
        c.pause().stop().destroy()
    }

    @Test fun infiniteCanvasSkipsPageAndPracticeActions() {
        val id = Repo.createNotebook("灵感",null,0,Template.BLANK,-1,600f,840f,true).id
        val c = open(id)
        idle()
        val root = c.get().window.decorView
        assertFalse(all(root).filterIsInstance<TextView>().any { it.isShown && it.text=="学习" })
        text(root,"页面").performClick()
        idle()
        val pw = panel(c.get())
        val labels = all(pw.contentView).filterIsInstance<TextView>().map { it.text.toString() }
        assertTrue("纸张模板与颜色" in labels)
        assertFalse("删除当前页" in labels)
        assertFalse("扩展页边留白" in labels)
        pw.dismiss()
        c.pause().stop().destroy()
    }

    @Test fun markdownAndMapGroupFileActions() {
        val md = Repo.createMarkdown("学习计划", null, "# 学习计划")
        val read = Robolectric.buildActivity(MarkdownActivity::class.java,
            Intent(App.instance, MarkdownActivity::class.java).putExtra(MarkdownActivity.EXTRA_ENTRY_ID, md.id)).setup()
        idle()
        assertTrue(text(read.get().window.decorView, "文件").performClick())
        idle()
        read.pause().stop().destroy()
        val id = Repo.createXMind("课程大纲", null).id
        val c = Robolectric.buildActivity(XMindActivity::class.java,
            Intent(App.instance, XMindActivity::class.java).putExtra(XMindActivity.EXTRA_ENTRY_ID, id)).setup()
        val root = c.get().window.decorView
        for (i in 0..100) {
            idle()
            if (all(root).filterIsInstance<TextView>().any { it.isShown && it.text in listOf("添加分支", "子节点") }) break
            Thread.sleep(15)
        }
        val labels = all(root).filterIsInstance<TextView>().filter { it.isShown }.map { it.text }
        assertTrue(labels.any { it in listOf("添加分支", "子节点") })
        assertFalse("整理分支" in labels)
        capture(root, "map")
        assertTrue(text(root, "文件").performClick())
        idle()
        c.pause().stop().destroy()
    }

    @Test fun pdfActionsFollowDocumentAndPageType() {
        val c = open()
        idle()
        val root = c.get().window.decorView
        val cv = all(root).filterIsInstance<InkCanvasView>().first()
        // Exercise the menu predicates only. No external PDF is opened in this test.
        val book = cv.notebook!!
        val page = book.pages.first()
        book.pdfFile = "example.pdf"
        fun choices(label: String): List<String> {
            text(root, label).performClick()
            idle()
            val pw = panel(c.get())
            val values = all(pw.contentView).filterIsInstance<TextView>().map { it.text.toString() }
            pw.dismiss()
            return values
        }
        assertTrue("PDF 批注汇总" in choices("学习"))
        assertTrue("PDF 目录" in choices("阅读"))
        assertFalse("选取本页文字与高亮" in choices("阅读"))
        page.pdfIndex = 0
        assertTrue("选取本页文字与高亮" in choices("阅读"))
        book.pdfFile = null
        page.pdfIndex = -1
        c.pause().stop().destroy()
    }

    @Test fun toolsStayReachableAcrossTabletWidths() {
        val c = open()
        idle()
        val root = c.get().window.decorView
        val rack = all(root).filterIsInstance<PenRack>().single()
        val header = all(root).filterIsInstance<NotebookHeader>().single()
        header.status.visibility = View.VISIBLE
        header.status.text = "手动同步"
        header.title.text = "长标题".repeat(48)
        header.document(false, true)
        val overflows = mutableListOf<String>()
        for (floating in listOf(false, true)) {
            rack.floating(floating)
            for (w in (320..1280 step 4) + listOf(1366, 1600)) {
                val exact = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
                for (v in listOf(header, rack)) {
                    v.measure(exact, View.MeasureSpec.UNSPECIFIED)
                    v.layout(0,0,w,v.measuredHeight)
                }
                if (rack.getChildAt(0).width > w) overflows += "笔盒 $w → ${rack.getChildAt(0).width}"
                assertTrue("标题宽度 $w", header.title.width > 0)
                val track = all(header).filterIsInstance<android.widget.HorizontalScrollView>().single()
                if (track.getChildAt(0).width > track.width) overflows += "导航 $w → ${track.getChildAt(0).width}"
            }
        }
        assertTrue(overflows.joinToString(), overflows.isEmpty())
        c.pause().stop().destroy()
    }

    @Test fun splitAndTabPickerOpenTheChosenBookAndReturnToWriting() {
        val other = Repo.createNotebook("课堂草稿", null, 0xff355270.toInt(), Template.LINED, -1, 600f, 840f)
        val c = open()
        val a = c.get()
        val root = a.window.decorView
        idle()
        fun choose(name: String) {
            idle()
            val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
            val list = dialog.listView
            val position = (0 until list.count).first { i ->
                val row = list.adapter.getView(i, null, list)
                all(row).filterIsInstance<TextView>().any { it.text == name }
            }
            assertTrue(list.adapter.isEnabled(position))
            assertTrue(list.performItemClick(list.adapter.getView(position, null, list), position, position.toLong()))
            idle()
        }
        fun notebooks() = all(root).filterIsInstance<InkCanvasView>().filter { it.isShown }.map { it.notebook!!.id }
        text(root, "分屏").performClick()
        choose("课堂草稿")
        assertEquals(2, notebooks().size)
        assertTrue(other.id in notebooks())
        val header = all(root).filterIsInstance<NotebookHeader>().single()
        assertEquals("高等数学 · 微积分", header.title.text.toString())
        val secondary = text(root, "课堂草稿")
        capture(root, "split")
        text(root, "文件").performClick()
        idle()
        val file = panel(a)
        text(file.contentView, "当前笔记 · 课堂草稿")
        (text(file.contentView, "重命名").parent.parent as View).performClick()
        idle()
        val rename = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        val edit = all(rename.window!!.decorView).filterIsInstance<android.widget.EditText>().single()
        assertEquals("课堂草稿", edit.text.toString())
        edit.setText("课堂练习")
        rename.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        idle()
        assertEquals("课堂练习", secondary.text.toString())
        assertEquals("高等数学 · 微积分", header.title.text.toString())
        header.title.performClick()
        idle()
        val primary = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("高等数学 · 微积分", all(primary.window!!.decorView)
            .filterIsInstance<android.widget.EditText>().single().text.toString())
        primary.dismiss()
        idle()
        text(root, "分屏").performClick()
        idle()
        val menu = panel(a)
        val close = text(menu.contentView, "关闭分屏")
        (close.parent.parent as View).performClick()
        idle()
        assertEquals(1, notebooks().size)
        assertFalse(other.id in notebooks())
        all(root).first { it.contentDescription == "新建或打开标签页" }.performClick()
        choose("课堂练习")
        assertEquals(listOf(other.id), notebooks())
        text(root, "×").performClick()
        idle()
        assertEquals(1, notebooks().size)
        assertFalse(all(root).filterIsInstance<TextView>().any { it.text == "×" && it.isShown })
        c.pause().stop().destroy()
    }

    @Test fun wideShelf() = checkShelf("wide")
    @Test @Config(qualifiers="w360dp-h720dp-port-mdpi") fun narrowShelf() = checkShelf("narrow")
}
